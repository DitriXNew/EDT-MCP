// SPDX-License-Identifier: AGPL-3.0-or-later
#[cfg(any(test, feature = "sidecar-model"))]
use base64::{engine::general_purpose::STANDARD, Engine};
use serde::Deserialize;
#[path = "protocol.rs"]
#[allow(dead_code)]
mod protocol;
use protocol::codes;
const MAX_LINE: usize = 8 * 1024 * 1024;
const MAX_TEXT_CHARS: usize = 65536;
const MAX_TEXTS: usize = 1024;
use serde_json::{json, Value};
use std::io::{self, BufRead, Write};

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Request {
    #[serde(default)]
    id: Value,
    method: String,
    #[serde(default)]
    params: Value,
}

#[derive(Deserialize, Clone, Copy)]
#[serde(rename_all = "snake_case")]
enum Role {
    Query,
    Document,
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Embed {
    texts: Vec<String>,
    role: Role,
    truncate_dim: Option<usize>,
}

#[cfg(any(test, feature = "sidecar-model"))]
fn normalize(mut vector: Vec<f32>, dim: usize) -> Result<Vec<f32>, String> {
    if dim == 0 || dim > vector.len() || vector.iter().any(|x| !x.is_finite()) {
        return Err("invalid dimension or non-finite vector".into());
    }
    vector.truncate(dim);
    let norm = vector
        .iter()
        .map(|&x| f64::from(x).powi(2))
        .sum::<f64>()
        .sqrt();
    if norm == 0.0 || !norm.is_finite() {
        return Err("zero or invalid vector norm".into());
    }
    vector
        .iter_mut()
        .for_each(|x| *x = (f64::from(*x) / norm) as f32);
    Ok(vector)
}

#[cfg(any(test, feature = "sidecar-model"))]
fn encode(vector: &[f32]) -> String {
    STANDARD.encode(
        vector
            .iter()
            .flat_map(|x| x.to_le_bytes())
            .collect::<Vec<_>>(),
    )
}

#[derive(Deserialize, Clone)]
#[serde(deny_unknown_fields)]
struct Configure {
    model_path: std::path::PathBuf,
    #[serde(default = "default_model_file")]
    model_file: String,
    #[serde(default = "default_max_length")]
    max_length: usize,
    #[serde(default = "default_threads")]
    intra_threads: serde_json::Number,
    #[serde(default)]
    device: Device,
    #[serde(default = "default_sessions")]
    sessions: usize,
    #[serde(default = "default_sessions")]
    micro_batch: usize,
    #[serde(default)]
    query_prefix: String,
    #[serde(default)]
    document_prefix: String,
    truncate_dim: Option<usize>,
}

fn default_model_file() -> String {
    "model.onnx".into()
}
fn default_max_length() -> usize {
    512
}
fn default_sessions() -> usize {
    1
}
fn default_threads() -> serde_json::Number {
    (available_threads() / 2).max(1).into()
}

fn available_threads() -> usize {
    std::thread::available_parallelism().map_or(1, |n| n.get())
}

#[derive(Deserialize, Default, Clone, Copy, PartialEq, Eq, Debug)]
#[serde(rename_all = "snake_case")]
enum Device {
    Auto,
    #[default]
    Cpu,
    Dml,
}

#[cfg(any(test, feature = "sidecar-model"))]
#[derive(Clone, Debug)]
struct Adapter {
    index: i32,
    name: String,
    vram: u64,
    software: bool,
    d3d12: bool,
}

#[cfg(any(test, feature = "sidecar-model"))]
fn resolve_device(
    requested: Device,
    adapters: &[Adapter],
    windows: bool,
) -> Result<(Option<Adapter>, Option<String>), String> {
    if requested == Device::Cpu {
        return Ok((None, None));
    }
    let adapter = adapters
        .iter()
        .filter(|a| {
            !a.software && a.d3d12 && !a.name.eq_ignore_ascii_case("Microsoft Basic Render Driver")
        })
        .max_by_key(|a| (a.vram, std::cmp::Reverse(a.index)))
        .cloned();
    if windows {
        if let Some(adapter) = adapter {
            // Nominal 2 GB cards can report slightly less dedicated memory via DXGI.
            const AUTO_MIN_VRAM: u64 = 1900 * 1024 * 1024;
            if requested == Device::Auto && adapter.vram < AUTO_MIN_VRAM {
                // The best hardware adapter is already below the floor, so
                // none of the remaining adapters can qualify for auto.
                return Ok((None, Some(format!(
                    "{} has {} MB dedicated video memory; auto requires a GPU with 2 GB or more; set device=gpu to use it",
                    adapter.name, adapter.vram / (1024 * 1024)
                ))));
            }
            return Ok((Some(adapter), None));
        }
    }
    let reason = if windows {
        "No hardware DirectX 12 adapter found"
    } else {
        "DirectML is supported only on Windows; use CPU"
    };
    if requested == Device::Dml {
        Err(format!("{reason}; check GPU drivers or select CPU"))
    } else {
        Ok((None, Some(reason.into())))
    }
}

#[cfg(any(test, feature = "sidecar-model"))]
fn load_device<T>(
    requested: Device,
    adapters: &[Adapter],
    windows: bool,
    mut load: impl FnMut(Option<&Adapter>, Option<String>) -> Result<T, String>,
) -> Result<T, String> {
    let (adapter, fallback) = resolve_device(requested, adapters, windows)?;
    if let Some(adapter) = adapter {
        match load(Some(&adapter), None) {
            Ok(result) => Ok(result),
            Err(error) if requested == Device::Auto => load(
                None,
                Some(format!("DirectML initialization failed: {error}")),
            ),
            Err(error) => Err(format!(
                "DirectML initialization failed: {error}; check GPU drivers or select CPU"
            )),
        }
    } else {
        load(None, fallback)
    }
}

#[cfg(feature = "sidecar-model")]
#[path = "ort_log.rs"]
mod ort_log;

#[cfg(all(windows, feature = "sidecar-model"))]
#[path = "dxgi.rs"]
mod dxgi;

impl Configure {
    fn validate_threads(&self) -> Result<(), String> {
        let limit = available_threads();
        let threads = self
            .intra_threads
            .as_u64()
            .and_then(|n| usize::try_from(n).ok())
            .filter(|n| (1..=limit).contains(n))
            .ok_or_else(|| {
                format!("intra_threads must be in 1..={limit} (available_parallelism)")
            })?;
        let total_limit = limit.saturating_mul(2);
        if self.sessions.saturating_mul(threads) > total_limit {
            return Err(format!(
                "sessions * intra_threads must be <= {total_limit} (2 * available_parallelism)"
            ));
        }
        Ok(())
    }

    fn validate(&self) -> Result<(), String> {
        if self.max_length < 2
            || self.max_length > 512
            || !(1..=4).contains(&self.sessions)
            || !(1..=32).contains(&self.micro_batch)
            || self.query_prefix.chars().count() > MAX_TEXT_CHARS
            || self.document_prefix.chars().count() > MAX_TEXT_CHARS
            || self.truncate_dim == Some(0)
        {
            return Err(
                "max_length 2..=512, sessions 1..=4, micro_batch 1..=32, positive truncation, bounded prefixes required".into(),
            );
        }
        let p = std::path::Path::new(&self.model_file);
        if p.file_name().and_then(|n| n.to_str()) != Some(self.model_file.as_str())
            || p.extension().and_then(|n| n.to_str()) != Some("onnx")
        {
            return Err("model_file must be an ONNX filename inside model_path".into());
        }
        if !cfg!(windows) && matches!(self.device, Device::Dml) {
            return Err("DirectML is supported only on Windows".into());
        }
        Ok(())
    }
}

#[cfg(any(test, feature = "sidecar-model"))]
fn sha256(bytes: &[u8]) -> String {
    hmac_sha256::Hash::hash(bytes)
        .iter()
        .map(|b| format!("{b:02x}"))
        .collect()
}

struct Backend {
    #[cfg(feature = "sidecar-model")]
    models: Vec<fastembed::TextEmbedding>,
    #[cfg(feature = "sidecar-model")]
    micro_batch: usize,
    dim: usize,
    default_dim: usize,
    query_prefix: String,
    document_prefix: String,
    info: Value,
}

impl Backend {
    #[cfg(not(feature = "sidecar-model"))]
    fn load(c: Configure) -> Result<Self, String> {
        // Read config even in the lightweight build; never synthesize embeddings.
        let _ = (c.model_path, c.query_prefix, c.document_prefix);
        Err("sidecar was built without fastembed".into())
    }

    #[cfg(feature = "sidecar-model")]
    fn load(c: Configure) -> Result<Self, String> {
        #[cfg(windows)]
        let adapters = if c.device == Device::Cpu {
            Vec::new()
        } else {
            dxgi::adapters()
        };
        #[cfg(not(windows))]
        let adapters = Vec::new();
        load_device(c.device, &adapters, cfg!(windows), |adapter, fallback| {
            Self::load_resolved(c.clone(), adapter, fallback)
        })
    }

    #[cfg(feature = "sidecar-model")]
    fn load_resolved(
        c: Configure,
        adapter: Option<&Adapter>,
        fallback: Option<String>,
    ) -> Result<Self, String> {
        use fastembed::{
            InitOptionsUserDefined, Pooling, TextEmbedding, TokenizerFiles,
            UserDefinedEmbeddingModel,
        };
        use std::fs;
        let read =
            |name: &str| fs::read(c.model_path.join(name)).map_err(|e| format!("read {name}: {e}"));
        let parse =
            |bytes: &[u8]| serde_json::from_slice::<Value>(bytes).map_err(|e| e.to_string());
        let mut files = serde_json::Map::new();
        let mut checked = |name: &str| -> Result<Vec<u8>, String> {
            let bytes = read(name)?;
            files.insert(name.into(), json!(sha256(&bytes)));
            Ok(bytes)
        };
        let onnx = checked(&c.model_file)?;
        let tokenizer = checked("tokenizer.json")?;
        let config = checked("config.json")?;
        let tokenizer_config = checked("tokenizer_config.json")?;
        let modules = parse(&checked("modules.json")?)?;
        let pooling = parse(&checked("1_Pooling/config.json")?)?;
        let model_hash = files[&c.model_file].as_str().unwrap().to_owned();
        // Reject unknown post-transformer modules rather than silently ignoring them.
        let chain = modules.as_array().ok_or("modules.json must be an array")?;
        let kind = |i: usize, suffix: &str| {
            chain
                .get(i)
                .and_then(|m| m["type"].as_str())
                .is_some_and(|t| t.rsplit('.').next() == Some(suffix))
        };
        if !kind(0, "Transformer")
            || !kind(1, "Pooling")
            || !(chain.len() == 2 || chain.len() == 3 && kind(2, "Normalize"))
            || chain[0]["path"] != ""
            || chain[1]["path"] != "1_Pooling"
            || pooling["include_prompt"] == false
        {
            return Err(
                "unsupported module chain; expected Transformer + mean Pooling (+ Normalize)"
                    .into(),
            );
        }
        let mean = match pooling.get("pooling_mode") {
            Some(mode) => mode == "mean",
            None => pooling["pooling_mode_mean_tokens"] == true,
        };
        if !mean
            || pooling
                .as_object()
                .ok_or("invalid pooling config")?
                .iter()
                .any(|(k, v)| {
                    k.starts_with("pooling_mode_") && k != "pooling_mode_mean_tokens" && v == true
                })
        {
            return Err("only mean pooling is supported".into());
        }
        let tc = parse(&tokenizer_config)?;
        let mc = parse(&config)?;
        if tc["pad_token"].as_str().is_none()
            || tc["model_max_length"]
                .as_f64()
                .filter(|n| *n >= 2.0)
                .is_none()
            || mc["pad_token_id"].as_u64().is_none()
            || tc["padding_side"] == "left"
            || tc["truncation_side"] == "left"
        {
            return Err("invalid tokenizer padding/truncation configuration".into());
        }
        let special = match fs::read(c.model_path.join("special_tokens_map.json")) {
            Ok(bytes) => {
                if !parse(&bytes)?.is_object() {
                    return Err("invalid special_tokens_map.json".into());
                }
                files.insert("special_tokens_map.json".into(), json!(sha256(&bytes)));
                bytes
            }
            Err(e) if e.kind() == io::ErrorKind::NotFound => b"{}".to_vec(),
            Err(e) => return Err(format!("read special_tokens_map.json: {e}")),
        };
        // fastembed 5.16 disables memory patterns and parallel execution for
        // DirectML in try_new_from_user_defined.
        #[cfg(windows)]
        let providers = adapter
            .map(|a| {
                vec![ort::ep::DirectML::default()
                    .with_device_id(a.index)
                    .build()
                    .error_on_failure()]
            })
            .unwrap_or_default();
        #[cfg(not(windows))]
        let providers = vec![];
        let sessions = if adapter.is_some() { 1 } else { c.sessions };
        let micro_batch = if adapter.is_some() || c.device == Device::Cpu {
            c.micro_batch
        } else {
            1
        };
        let model_max = mc["max_position_embeddings"].as_u64().unwrap_or(512) as usize;
        let max_length = c.max_length.min(model_max);
        if max_length < 2 {
            return Err("invalid model position limit".into());
        }
        let make_model = || {
            TextEmbedding::try_new_from_user_defined(
                UserDefinedEmbeddingModel::new(
                    onnx.clone(),
                    TokenizerFiles {
                        tokenizer_file: tokenizer.clone(),
                        config_file: config.clone(),
                        tokenizer_config_file: tokenizer_config.clone(),
                        special_tokens_map_file: special.clone(),
                    },
                )
                .with_pooling(Pooling::Mean),
                InitOptionsUserDefined::new()
                    .with_max_length(max_length)
                    .with_intra_threads(
                        c.intra_threads.as_u64().expect("validated threads") as usize
                    )
                    .with_execution_providers(providers.clone()),
            )
            .map_err(|e| format!("load model: {e}"))
        };
        let mut model = make_model()?;
        let max_length = model
            .tokenizer
            .get_truncation()
            .ok_or("tokenizer truncation is unset")?
            .max_length;
        let mut probe = model.embed(["probe"], Some(1)).map_err(|e| e.to_string())?;
        if probe.len() != 1 {
            return Err("model returned wrong vector count".into());
        }
        let dim = probe[0].len();
        let expected_dim = pooling["embedding_dimension"]
            .as_u64()
            .or_else(|| pooling["word_embedding_dimension"].as_u64());
        if expected_dim != Some(dim as u64) {
            return Err("pooling dimension mismatch".into());
        }
        let default_dim = c.truncate_dim.unwrap_or(dim);
        normalize(probe.remove(0), default_dim)?;
        let info = json!({
            "configured": true, "model_fingerprint": model_hash, "file_sha256": files,
            "max_length": max_length, "model_dim": dim, "dim": default_dim,
            "device": if adapter.is_some() { "dml" } else { "cpu" },
            "adapter_name": adapter.map(|a| &a.name), "dedicated_vram": adapter.map(|a| a.vram),
            "fallback_reason": fallback,
            "sessions_reason": if adapter.is_some() && c.sessions > 1 { Some("DirectML uses one session per adapter") } else { None },
            "intra_threads": c.intra_threads, "sessions": sessions,
            "inference_batch_size": micro_batch, "query_batch_size": 1,
            "query_prefix": c.query_prefix, "document_prefix": c.document_prefix,
            "module_chain": ["mean_pooling", "l2_normalize"]
        });
        let mut models = vec![model];
        for _ in 1..sessions {
            models.push(make_model()?);
        }
        Ok(Self {
            models,
            micro_batch,
            dim,
            default_dim,
            query_prefix: c.query_prefix,
            document_prefix: c.document_prefix,
            info,
        })
    }

    fn embed(&mut self, req: Embed) -> Result<Value, String> {
        let dim = req.truncate_dim.unwrap_or(self.default_dim);
        if dim == 0 || dim > self.dim {
            return Err("truncate_dim exceeds model dimension or is zero".into());
        }
        let prefix = match req.role {
            Role::Query => &self.query_prefix,
            Role::Document => &self.document_prefix,
        };
        #[cfg(feature = "sidecar-model")]
        {
            let mut texts = req
                .texts
                .iter()
                .enumerate()
                .map(|(i, t)| (i, format!("{prefix}{t}")))
                .collect::<Vec<_>>();
            let batch = if matches!(req.role, Role::Document) {
                self.micro_batch
            } else {
                1
            };
            if batch > 1 {
                let tokenizer = &self.models[0].tokenizer;
                let mut lengths = Vec::with_capacity(texts.len());
                for (_, t) in &texts {
                    lengths.push(
                        tokenizer
                            .encode(t.as_str(), true)
                            .map_err(|e| format!("Tokenizer could not encode input: {e}"))?
                            .len(),
                    );
                }
                texts.sort_by_key(|(i, _)| lengths[*i]);
            }
            let n = self.models.len();
            let model_dim = self.dim;
            let mut vectors = vec![String::new(); texts.len()];
            std::thread::scope(|scope| -> Result<(), String> {
                let handles = self
                    .models
                    .iter_mut()
                    .enumerate()
                    .map(|(slot, model)| {
                        let texts = &texts;
                        scope.spawn(move || -> Result<Vec<(usize, String)>, String> {
                            let mut result = Vec::new();
                            for group in texts.chunks(batch).skip(slot).step_by(n) {
                                let outputs = model
                                    .embed(
                                        group.iter().map(|(_, t)| t.as_str()).collect::<Vec<_>>(),
                                        Some(batch),
                                    )
                                    .map_err(|e| e.to_string())?;
                                if outputs.len() != group.len() {
                                    return Err("wrong vector count".into());
                                }
                                for ((i, _), v) in group.iter().zip(outputs) {
                                    if v.len() != model_dim {
                                        return Err("wrong dimension".into());
                                    }
                                    result.push((*i, encode(&normalize(v, dim)?)));
                                }
                            }
                            Ok(result)
                        })
                    })
                    .collect::<Vec<_>>();
                let mut error = None;
                for handle in handles {
                    match handle.join() {
                        Ok(Ok(items)) => {
                            for (i, v) in items {
                                vectors[i] = v;
                            }
                        }
                        Ok(Err(e)) => error = Some(e),
                        Err(_) => error = Some("model worker panicked".into()),
                    }
                }
                error.map_or(Ok(()), Err)
            })?;
            Ok(json!({"dim": dim, "encoding": "base64-f32le", "vectors": vectors}))
        }
        #[cfg(not(feature = "sidecar-model"))]
        {
            let _ = (req.texts, prefix);
            Err("sidecar was built without fastembed".into())
        }
    }
}

#[cfg(test)]
fn embed_all(
    texts: &[String],
    prefix: &str,
    model_dim: usize,
    dim: usize,
    mut infer: impl FnMut(&str) -> Result<Vec<Vec<f32>>, String>,
) -> Result<Vec<String>, String> {
    texts
        .iter()
        .map(|text| {
            let mut result = infer(&format!("{prefix}{text}"))?;
            if result.len() != 1 || result[0].len() != model_dim {
                return Err("model returned wrong vector count or dimension".into());
            }
            Ok(encode(&normalize(result.remove(0), dim)?))
        })
        .collect()
}

fn response(id: Value, result: Result<Value, (&'static str, String)>) -> Value {
    match result {
        Ok(result) => json!({"id": id, "ok": true, "result": result}),
        Err((code, message)) => {
            json!({"id": id, "ok": false, "error": {"code": code, "message": message}})
        }
    }
}

fn parse<T: serde::de::DeserializeOwned>(v: Value) -> Result<T, (&'static str, String)> {
    serde_json::from_value(v).map_err(|e| (codes::BAD_PAYLOAD, e.to_string()))
}

fn dispatch(state: &mut Option<Backend>, request: Request) -> (Value, bool) {
    let Request { id, method, params } = request;
    let mut stop = false;
    let result = (|| match method.as_str() {
        "configure" => {
            let c: Configure = parse(params)?;
            c.validate().map_err(|e| (codes::BAD_PAYLOAD, e))?;
            c.validate_threads()
                .map_err(|e| (codes::INVALID_CONFIG, e))?;
            *state = None;
            let backend = Backend::load(c).map_err(|e| {
                eprintln!("model_load_failed: {e}");
                (codes::MODEL_LOAD_FAILED, e)
            })?;
            let info = backend.info.clone();
            *state = Some(backend);
            Ok(info)
        }
        "embed" => {
            let req: Embed = parse(params)?;
            if req.texts.len() > MAX_TEXTS {
                return Err((
                    codes::REQUEST_TOO_LARGE,
                    format!("texts exceeds {MAX_TEXTS} entries"),
                ));
            }
            if req.texts.iter().any(|t| t.chars().count() > MAX_TEXT_CHARS) {
                return Err((
                    codes::TEXT_TOO_LARGE,
                    "text exceeds 65536 characters".into(),
                ));
            }
            let backend = state
                .as_mut()
                .ok_or((codes::NOT_CONFIGURED, "configure a model first".into()))?;
            let prefix = match req.role {
                Role::Document => &backend.document_prefix,
                Role::Query => &backend.query_prefix,
            };
            if req
                .texts
                .iter()
                .any(|t| t.chars().count() + prefix.chars().count() > MAX_TEXT_CHARS)
            {
                return Err((
                    codes::TEXT_TOO_LARGE,
                    "prefixed text exceeds 65536 characters".into(),
                ));
            }
            if req.truncate_dim.is_some_and(|d| d == 0 || d > backend.dim) {
                return Err((codes::BAD_PAYLOAD, "invalid truncate_dim".into()));
            }
            backend
                .embed(req)
                .map_err(|e| (embedding_error_code(&e), e))
        }
        "info" => Ok(json!({"protocol": 1, "version": env!("CARGO_PKG_VERSION"),
                "fastembed": cfg!(feature = "sidecar-model"), "directml": cfg!(all(windows, feature = "sidecar-model")),
                "model": state.as_ref().map(|b| &b.info)})),
        "shutdown" => {
            stop = true;
            Ok(json!({"shutdown": true}))
        }
        _ => Err((codes::UNKNOWN_METHOD, format!("unknown method {method}"))),
    })();
    (response(id, result), stop)
}

// Keep protocol classification at the embed dispatch boundary.
fn embedding_error_code(message: &str) -> &'static str {
    // fastembed 5.16.0 adds these contexts at encode_batch, before ONNX
    // execution. The micro-batch length sort has its own explicit context.
    if message == "Failed to encode the batch."
        || message == "Tokenizer returned empty encodings"
        || message.starts_with("Tokenizer could not encode input:")
    {
        codes::TOKENIZE_FAILED
    } else {
        codes::EMBED_FAILED
    }
}

// Drain oversized lines without ever retaining more than MAX_LINE bytes.
fn bounded_line(input: &mut impl BufRead) -> io::Result<Option<Result<Vec<u8>, ()>>> {
    let mut line = Vec::new();
    let mut oversized = false;
    loop {
        let buf = input.fill_buf()?;
        if buf.is_empty() {
            return Ok(if oversized {
                Some(Err(()))
            } else if line.is_empty() {
                None
            } else {
                Some(Ok(line))
            });
        }
        let end = buf.iter().position(|&b| b == b'\n');
        let count = end.unwrap_or(buf.len());
        if !oversized && line.len() + count <= MAX_LINE {
            line.extend_from_slice(&buf[..count]);
        } else {
            oversized = true;
        }
        input.consume(count + usize::from(end.is_some()));
        if end.is_some() {
            return Ok(Some(if oversized { Err(()) } else { Ok(line) }));
        }
    }
}

// Recover only the top-level id, never dispatch a repaired request. IgnoredAny
// skips string contents (including unpaired surrogate escapes). Keep an id
// already parsed if syntax later in the object is broken.
fn recover_id(line: &[u8]) -> Value {
    use serde::de::{IgnoredAny, MapAccess, Visitor};
    struct IdVisitor<'a>(&'a mut Value);
    impl<'de> Visitor<'de> for IdVisitor<'_> {
        type Value = ();
        fn expecting(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
            f.write_str("a request object")
        }
        fn visit_map<M: MapAccess<'de>>(self, mut map: M) -> Result<(), M::Error> {
            while let Some(key) = map.next_key::<String>()? {
                if key == "id" {
                    *self.0 = map.next_value()?;
                } else {
                    map.next_value::<IgnoredAny>()?;
                }
            }
            Ok(())
        }
    }
    let lossy = String::from_utf8_lossy(line);
    let mut id = Value::Null;
    let _ = serde::Deserializer::deserialize_map(
        &mut serde_json::Deserializer::from_str(&lossy),
        IdVisitor(&mut id),
    );
    id
}

fn serve(mut input: impl BufRead, mut output: impl Write) -> io::Result<()> {
    let mut state = None;
    while let Some(line) = bounded_line(&mut input)? {
        let (reply, stop) = match line {
            Err(()) => (
                response(
                    Value::Null,
                    Err((codes::REQUEST_TOO_LARGE, "line exceeds 8 MiB".into())),
                ),
                false,
            ),
            Ok(line) if line.iter().all(|b| b.is_ascii_whitespace()) => continue,
            Ok(line) => match serde_json::from_slice::<Value>(&line) {
                Ok(value) => {
                    let id = value.get("id").cloned().unwrap_or(Value::Null);
                    match parse::<Request>(value) {
                        Ok(request) => {
                            match std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
                                dispatch(&mut state, request)
                            })) {
                                Ok(result) => result,
                                Err(_) => {
                                    state = None;
                                    (
                                        response(
                                            id,
                                            Err((
                                                codes::INTERNAL,
                                                "model operation panicked".into(),
                                            )),
                                        ),
                                        false,
                                    )
                                }
                            }
                        }
                        Err(e) => (response(id, Err(e)), false),
                    }
                }
                Err(e) => (
                    response(recover_id(&line), Err((codes::BAD_PAYLOAD, e.to_string()))),
                    false,
                ),
            },
        };
        serde_json::to_writer(&mut output, &reply)?;
        writeln!(output)?;
        output.flush()?;
        if stop {
            break;
        }
    }
    Ok(())
}

fn parse_pid(value: &str, source: &str) -> io::Result<i32> {
    value
        .parse::<i32>()
        .ok()
        .filter(|&pid| pid > 0)
        .ok_or_else(|| {
            io::Error::new(
                io::ErrorKind::InvalidInput,
                format!("invalid {source}: expected a positive PID"),
            )
        })
}

fn parent_arg() -> io::Result<Option<i32>> {
    let mut args = std::env::args_os().skip(1);
    let mut parent = None;
    while let Some(arg) = args.next() {
        if arg == "--parent-pid" && parent.is_none() {
            let value = args.next().unwrap_or_default();
            parent = Some(parse_pid(&value.to_string_lossy(), "--parent-pid")?);
        } else {
            return Err(io::Error::new(
                io::ErrorKind::InvalidInput,
                format!("unknown or repeated argument: {}", arg.to_string_lossy()),
            ));
        }
    }
    Ok(parent)
}

#[cfg(target_os = "linux")]
fn bind_parent(parent: Option<i32>) -> io::Result<()> {
    unsafe {
        let parent = match parent {
            Some(pid) => pid,
            None => std::env::var("RCORE_SIDECAR_PARENT_PID")
                .ok()
                .map(|value| parse_pid(&value, "RCORE_SIDECAR_PARENT_PID"))
                .transpose()?
                .unwrap_or_else(|| libc::getppid()),
        };
        if libc::prctl(
            libc::PR_SET_PDEATHSIG,
            libc::SIGKILL as libc::c_ulong,
            0 as libc::c_ulong,
            0 as libc::c_ulong,
            0 as libc::c_ulong,
        ) != 0
        {
            return Err(io::Error::last_os_error());
        }
        if libc::getppid() != parent {
            return Err(io::Error::new(
                io::ErrorKind::NotFound,
                "parent PID mismatch",
            ));
        }
    }
    Ok(())
}

fn main() -> io::Result<()> {
    let _parent = parent_arg()?;
    #[cfg(target_os = "linux")]
    bind_parent(_parent)?;
    // Each model already has its own ONNX thread pool. Singleton tokenization
    // does not benefit from an additional machine-wide Rayon pool.
    #[cfg(feature = "sidecar-model")]
    std::env::set_var("TOKENIZERS_PARALLELISM", "false");
    #[cfg(feature = "sidecar-model")]
    tracing_subscriber::fmt()
        .with_writer(io::stderr)
        .with_ansi(false)
        .with_max_level(tracing_subscriber::filter::LevelFilter::WARN)
        .init();
    // Before any other ort call: keeps ORT messages that are not UTF-8.
    #[cfg(feature = "sidecar-model")]
    if !ort_log::install() {
        tracing::warn!(target: ort_log::TARGET, "raw ONNX Runtime log bridge not installed");
    }
    serve(io::stdin().lock(), io::stdout().lock())
}

#[cfg(test)]
mod tests {
    #[test]
    fn tokenizer_failures_have_distinct_protocol_code() {
        assert_eq!(
            embedding_error_code("Failed to encode the batch."),
            "tokenize_failed"
        );
        assert_eq!(
            embedding_error_code("Tokenizer returned empty encodings"),
            "tokenize_failed"
        );
        assert_eq!(
            embedding_error_code("Tokenizer could not encode input: invalid input"),
            "tokenize_failed"
        );
        assert_eq!(
            embedding_error_code("DirectML device removed"),
            "embed_failed"
        );
    }

    #[test]
    fn omitted_device_defaults_to_cpu() {
        let config: Configure = serde_json::from_str(r#"{"model_path":"model"}"#).unwrap();
        assert_eq!(config.device, Device::Cpu);
    }

    use super::*;

    #[test]
    fn device_resolution() {
        let make = |index, name: &str, vram, software, d3d12| Adapter {
            index,
            name: name.into(),
            vram,
            software,
            d3d12,
        };
        let adapters = [
            make(0, "Microsoft Basic Render Driver", 100, false, true),
            make(1, "Software", 200, true, true),
            make(2, "Old", 300, false, false),
            make(3, "GPU", 4 * 1024 * 1024 * 1024, false, true),
            make(4, "GPU2", 2 * 1024 * 1024 * 1024, false, true),
        ];
        assert_eq!(
            resolve_device(Device::Auto, &adapters, true)
                .unwrap()
                .0
                .unwrap()
                .index,
            3
        );
        assert!(resolve_device(Device::Cpu, &adapters, true)
            .unwrap()
            .0
            .is_none());
        assert!(resolve_device(Device::Auto, &adapters[..3], true)
            .unwrap()
            .1
            .is_some());
        assert!(resolve_device(Device::Dml, &adapters[..3], true).is_err());
        assert!(resolve_device(Device::Dml, &adapters, false).is_err());
        assert!(resolve_device(Device::Auto, &[], false)
            .unwrap()
            .1
            .is_some());
    }

    #[test]
    fn auto_accepts_nominal_two_gb_cards_but_refuses_one_gb() {
        let integrated = Adapter {
            index: 0,
            name: "Intel(R) UHD Graphics".into(),
            vram: 1024 * 1024 * 1024,
            software: false,
            d3d12: true,
        };
        let (adapter, reason) = resolve_device(Device::Auto, &[integrated.clone()], true).unwrap();
        assert!(adapter.is_none());
        let reason = reason.unwrap();
        assert!(reason.contains("Intel(R) UHD Graphics"));
        assert!(reason.contains("1024 MB"));
        assert!(reason.contains("2 GB"));
        assert!(reason.contains("device=gpu"));
        assert_eq!(
            resolve_device(Device::Dml, &[integrated.clone()], true)
                .unwrap()
                .0
                .unwrap()
                .index,
            0
        );
        let eligible = Adapter {
            index: 1,
            name: "Discrete".into(),
            vram: 1990 * 1024 * 1024,
            ..integrated.clone()
        };
        assert_eq!(
            resolve_device(Device::Auto, &[integrated, eligible], true)
                .unwrap()
                .0
                .unwrap()
                .index,
            1
        );
    }

    #[test]
    fn nominal_two_gb_floor_and_refusal_message() {
        let mut gpu = Adapter {
            index: 0,
            name: "GPU".into(),
            vram: 1900 * 1024 * 1024,
            software: false,
            d3d12: true,
        };
        assert!(resolve_device(Device::Auto, &[gpu.clone()], true)
            .unwrap()
            .0
            .is_some());
        gpu.vram -= 1;
        let (adapter, reason) = resolve_device(Device::Auto, &[gpu], true).unwrap();
        assert!(adapter.is_none());
        assert_eq!(reason.unwrap(),
            "GPU has 1899 MB dedicated video memory; auto requires a GPU with 2 GB or more; set device=gpu to use it");
    }

    #[test]
    fn auto_retries_cpu_on_directml_initialization_failure() {
        let adapter = Adapter {
            index: 0,
            name: "GPU".into(),
            vram: 2 * 1024 * 1024 * 1024,
            software: false,
            d3d12: true,
        };
        let mut calls = Vec::new();
        let result = load_device(Device::Auto, &[adapter.clone()], true, |gpu, reason| {
            calls.push(gpu.is_some());
            if gpu.is_some() {
                Err("registration failed".into())
            } else {
                Ok(reason.unwrap())
            }
        })
        .unwrap();
        assert_eq!(calls, [true, false]);
        assert!(result.contains("registration failed"));
        let mut calls = 0;
        let result = load_device(Device::Dml, &[adapter], true, |_, _| {
            calls += 1;
            Err::<(), _>("registration failed".into())
        });
        assert_eq!(calls, 1);
        assert!(result.unwrap_err().contains("check GPU drivers"));
    }

    #[test]
    fn encoding_and_truncation() {
        assert_eq!(encode(&[1.0, -2.0]), "AACAPwAAAMA=");
        let v = normalize(vec![3.0, 4.0, 100.0], 2).unwrap();
        assert_eq!(v, vec![0.6, 0.8]);
        assert!(normalize(vec![0.0, 0.0], 2).is_err());
        assert!(normalize(vec![1.0, f32::NAN], 1).is_err());
        assert!(normalize(vec![1.0], 2).is_err());
    }

    #[test]
    fn batch_is_atomic_and_prefixes_are_exact() {
        let texts = vec!["first".into(), "second".into()];
        let mut calls = vec![];
        let result = embed_all(&texts, "prefix: ", 2, 2, |text| {
            calls.push(text.to_owned());
            if text.ends_with("second") {
                Err("inference failed".into())
            } else {
                Ok(vec![vec![3.0, 4.0]])
            }
        });
        assert_eq!(result.unwrap_err(), "inference failed");
        assert_eq!(calls, ["prefix: first", "prefix: second"]);
        assert!(embed_all(&texts, "", 2, 2, |_| Ok(vec![vec![0.0, 0.0]])).is_err());
        assert!(embed_all(&texts, "", 2, 2, |_| Ok(vec![])).is_err());
        assert!(embed_all(&texts, "", 2, 2, |_| Ok(vec![vec![1.0]])).is_err());
        assert!(
            embed_all(&[], "", 2, 2, |_| panic!("empty batch ran inference"))
                .unwrap()
                .is_empty()
        );
    }

    #[test]
    fn fingerprint() {
        assert_eq!(
            sha256(b"abc"),
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
        );
    }

    #[test]
    fn protocol_errors_and_eof() {
        let lines = r#"
{"id":1,"method":"info"}
{"id":2,"method":"embed","params":{"texts":["x"],"role":"document"}}
{"id":3,"method":"configure","params":{"model_path":"missing"}}
{"id":4,"method":"unknown"}
{"id":5,"method":"info"}"#;
        let mut output = Vec::new();
        serve(lines.as_bytes(), &mut output).unwrap();
        let replies: Vec<Value> = String::from_utf8(output)
            .unwrap()
            .lines()
            .map(|l| serde_json::from_str(l).unwrap())
            .collect();
        assert_eq!(replies.len(), 5);
        assert_eq!(replies[0]["id"], 1);
        assert_eq!(replies[0]["result"]["protocol"], 1);
        assert_eq!(replies[1]["error"]["code"], "not_configured");
        assert_eq!(replies[2]["error"]["code"], "model_load_failed");
        assert_eq!(replies[3]["error"]["code"], "unknown_method");
        assert!(replies[4]["result"]["model"].is_null());
    }

    #[test]
    fn shutdown_stops_reading() {
        let mut output = Vec::new();
        serve(
            b"{\"method\":\"shutdown\"}\n{\"method\":\"info\"}\n".as_slice(),
            &mut output,
        )
        .unwrap();
        assert_eq!(String::from_utf8(output).unwrap().lines().count(), 1);
    }

    #[cfg(feature = "sidecar-model")]
    #[test]
    #[cfg_attr(
        not(sidecar_test_model),
        ignore = "requires RCORE_SIDECAR_TEST_MODEL_DIR"
    )]
    fn real_model_batch_independence() {
        let path = std::path::PathBuf::from(
            std::env::var_os("RCORE_SIDECAR_TEST_MODEL_DIR").expect("set model dir"),
        );
        let model_file = "model-int8.onnx";
        let text = "Получить значение";
        let requests = [
            json!({"id":1,"method":"configure","params":{"model_path": path,
                "model_file":model_file,"device":"cpu","sessions":2,"truncate_dim":256,"document_prefix":"search_document: "}}),
            json!({"id":2,"method":"embed","params":{"texts":[text],"role":"document"}}),
            json!({"id":3,"method":"embed","params":{"texts":["Different text".repeat(80),text,"abc"],"role":"document"}}),
            json!({"id":4,"method":"embed","params":{"texts":[format!("search_document: {text}")],"role":"query"}}),
            json!({"id":5,"method":"embed","params":{"texts":[text],"role":"document","truncate_dim":64}}),
            json!({"id":6,"method":"embed","params":{"texts":[],"role":"document"}}),
            json!({"id":7,"method":"embed","params":{"texts":[text],"role":"document","truncate_dim":9999}}),
            json!({"id":8,"method":"info"}),
            json!({"id":9,"method":"configure","params":{"model_path":path.join("missing")}}),
            json!({"id":10,"method":"embed","params":{"texts":[text],"role":"document"}}),
        ];
        let input = requests
            .iter()
            .map(Value::to_string)
            .collect::<Vec<_>>()
            .join("\n");
        let mut output = Vec::new();
        serve(input.as_bytes(), &mut output).unwrap();
        let replies: Vec<Value> = String::from_utf8(output)
            .unwrap()
            .lines()
            .map(|line| serde_json::from_str(line).unwrap())
            .collect();
        assert_eq!(replies.len(), requests.len());
        assert_eq!(replies[0]["ok"], true, "{}", replies[0]);
        let configured = &replies[0]["result"];
        assert_eq!(configured["max_length"], 512);
        assert_eq!(configured["sessions"], 2);
        assert_eq!(
            configured["model_fingerprint"],
            sha256(&std::fs::read(path.join(model_file)).unwrap())
        );
        assert_eq!(
            configured["file_sha256"][model_file],
            configured["model_fingerprint"]
        );
        assert!(replies[1..6].iter().all(|reply| reply["ok"] == true));
        let vector = &replies[1]["result"]["vectors"][0];
        assert_eq!(vector, &replies[2]["result"]["vectors"][1]);
        assert_eq!(vector, &replies[3]["result"]["vectors"][0]);
        for (v, dim) in [(vector, 256), (&replies[4]["result"]["vectors"][0], 64)] {
            let bytes = STANDARD.decode(v.as_str().unwrap()).unwrap();
            assert_eq!(bytes.len(), dim * 4);
            let norm: f32 = bytes
                .chunks_exact(4)
                .map(|b| f32::from_le_bytes(b.try_into().unwrap()).powi(2))
                .sum();
            assert!((norm - 1.0).abs() < 1e-5);
        }
        assert_eq!(replies[5]["result"]["vectors"], json!([]));
        assert_eq!(replies[6]["error"]["code"], "bad_payload");
        assert_eq!(replies[7]["result"]["model"], *configured);
        assert_eq!(replies[8]["error"]["code"], "model_load_failed");
        assert_eq!(replies[9]["error"]["code"], "not_configured");
    }
}
