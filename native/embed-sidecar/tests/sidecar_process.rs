// SPDX-License-Identifier: AGPL-3.0-or-later
use serde_json::Value;
use std::io::Write;
use std::process::{Command, Stdio};

fn run_requests(input: &[u8]) -> Vec<Value> {
    let mut child = Command::new(env!("CARGO_BIN_EXE_rcore-sidecar"))
        .stdin(Stdio::piped())
        .stdout(Stdio::piped())
        .stderr(Stdio::piped())
        .spawn()
        .unwrap();
    child.stdin.take().unwrap().write_all(input).unwrap();
    let output = child.wait_with_output().unwrap();
    assert!(output.status.success(), "{:?}", output.stderr);
    String::from_utf8(output.stdout)
        .unwrap()
        .lines()
        .map(|line| serde_json::from_str(line).unwrap())
        .collect()
}

#[test]
fn malformed_requests_echo_recoverable_top_level_ids() {
    let replies = run_requests(
        b"{\"id\":17,\"method\":\"embed\",\"params\":{\"texts\":[\"\xff\"]}}\n\
        {\"method\":\"embed\",\"params\":{\"texts\":[\"\\ud800\"]},\"id\":\"surrogate\"}\n\
        {\"id\":{\"a\":1},\"method\":\n\
        {\"params\":{\"id\":99},\"method\":\n\
        {\"id\":5,\"jsonrpc\":\"2.0\",\"method\":\"info\"}\n\
        {\"id\":6,\"method\":\"info\"}\n",
    );
    assert_eq!(replies.len(), 6);
    for (reply, id) in replies[..5].iter().zip([
        serde_json::json!(17),
        serde_json::json!("surrogate"),
        serde_json::json!({"a":1}),
        Value::Null,
        serde_json::json!(5),
    ]) {
        assert_eq!(reply["id"], id);
        assert_eq!(reply["error"]["code"], "bad_payload");
    }
    assert_eq!(replies[5]["ok"], true);
}

#[test]
fn thread_and_text_limits_precede_model_loading() {
    use serde_json::json;
    let cores = std::thread::available_parallelism().map_or(1, |n| n.get());
    let config = |threads, sessions| {
        json!({"method":"configure","params":{
        "model_path":"missing","intra_threads":threads,"sessions":sessions}})
    };
    let embed = |n| json!({"method":"embed","params":{"texts":vec![""; n],"role":"query"}});
    let requests = [
        config(100000, 1),
        config(0, 1),
        config(cores + 1, 1),
        config(cores, 3),
        config(cores, 2),
        embed(1025),
        embed(1024),
    ];
    let input = requests
        .iter()
        .map(Value::to_string)
        .collect::<Vec<_>>()
        .join("\n");
    let replies = run_requests(input.as_bytes());
    assert_eq!(replies.len(), requests.len());
    for r in &replies[..3] {
        assert_eq!(r["error"]["code"], "invalid_config");
        assert!(r["error"]["message"]
            .as_str()
            .unwrap()
            .contains(&format!("1..={cores}")));
    }
    assert_eq!(replies[3]["error"]["code"], "invalid_config");
    assert!(replies[3]["error"]["message"]
        .as_str()
        .unwrap()
        .contains(&format!("<= {}", 2 * cores)));
    assert_eq!(replies[4]["error"]["code"], "model_load_failed");
    assert_eq!(replies[5]["error"]["code"], "request_too_large");
    assert!(replies[5]["error"]["message"]
        .as_str()
        .unwrap()
        .contains("1024"));
    assert_eq!(replies[6]["error"]["code"], "not_configured");
    let invalid_numbers = [json!(-1), json!(u64::MAX), json!(1.5)];
    for threads in invalid_numbers {
        let request =
            json!({"method":"configure","params":{"model_path":"missing","intra_threads":threads}});
        let replies = run_requests(request.to_string().as_bytes());
        assert_eq!(replies[0]["error"]["code"], "invalid_config");
        assert!(replies[0]["error"]["message"]
            .as_str()
            .unwrap()
            .contains(&format!("1..={cores}")));
    }
}

#[test]
fn invalid_command_line_is_rejected() {
    for args in [
        vec!["--unknown"],
        vec!["--parent-pid"],
        vec!["--parent-pid", "0"],
        vec!["--parent-pid", "1", "--parent-pid", "2"],
    ] {
        let out = Command::new(env!("CARGO_BIN_EXE_rcore-sidecar"))
            .args(&args)
            .stdin(Stdio::null())
            .output()
            .unwrap();
        assert!(!out.status.success(), "{args:?}");
        assert!(out.stdout.is_empty());
        assert!(String::from_utf8_lossy(&out.stderr).contains(args[0]));
    }
}

#[test]
fn process_exits_on_eof_and_keeps_stdout_json_only() {
    let mut child = Command::new(env!("CARGO_BIN_EXE_rcore-sidecar"))
        .stdin(Stdio::piped())
        .stdout(Stdio::piped())
        .stderr(Stdio::piped())
        .spawn()
        .unwrap();
    child
        .stdin
        .take()
        .unwrap()
        .write_all(
            b"{\"id\":\"hello\",\"method\":\"info\"}\nnot json\n{\"id\":3,\"method\":\"info\"}\n",
        )
        .unwrap();
    // Closing the handle sends EOF; no shutdown request is needed.
    let output = child.wait_with_output().unwrap();
    assert!(output.status.success(), "{:?}", output.stderr);
    let lines: Vec<Value> = String::from_utf8(output.stdout)
        .unwrap()
        .lines()
        .map(|line| serde_json::from_str(line).unwrap())
        .collect();
    assert_eq!(lines.len(), 3);
    assert_eq!(lines[0]["id"], "hello");
    assert_eq!(lines[0]["result"]["protocol"], 1);
    assert_eq!(lines[1]["error"]["code"], "bad_payload");
    assert_eq!(lines[2]["id"], 3);
}

#[test]
fn malformed_and_bounded_lines_recover() {
    use serde_json::json;
    let mut child = Command::new(env!("CARGO_BIN_EXE_rcore-sidecar"))
        .stdin(Stdio::piped())
        .stdout(Stdio::piped())
        .stderr(Stdio::piped())
        .spawn()
        .unwrap();
    let mut input = child.stdin.take().unwrap();
    let writer = std::thread::spawn(move || {
        input
            .write_all(b" \r\n\n\xff\n{\"id\":7,\"method\":\"info\",\"extra\":true}\n")
            .unwrap();
        input.write_all(&vec![b'x'; 8 * 1024 * 1024 + 1]).unwrap();
        input.write_all(b"\n").unwrap();
        writeln!(
            input,
            "{}",
            json!({"id":8,"method":"embed","params":{"texts":["я".repeat(65537)],"role":"query"}})
        )
        .unwrap();
        input
            .write_all(b"{\"id\":9,\"method\":\"info\"}\n")
            .unwrap();
    });
    let output = child.wait_with_output().unwrap();
    writer.join().unwrap();
    assert!(output.status.success());
    let lines: Vec<Value> = String::from_utf8(output.stdout)
        .unwrap()
        .lines()
        .map(|l| serde_json::from_str(l).unwrap())
        .collect();
    assert_eq!(lines.len(), 5);
    assert_eq!(lines[0]["error"]["code"], "bad_payload");
    assert_eq!(lines[1]["id"], 7);
    assert_eq!(lines[1]["error"]["code"], "bad_payload");
    assert_eq!(lines[2]["error"]["code"], "request_too_large");
    assert_eq!(lines[3]["error"]["code"], "text_too_large");
    assert_eq!(lines[4]["id"], 9);
}

#[cfg(target_os = "linux")]
#[test]
fn parent_pid_mismatch_is_error() {
    let out = Command::new(env!("CARGO_BIN_EXE_rcore-sidecar"))
        .env("RCORE_SIDECAR_PARENT_PID", "2147483647")
        .stdin(Stdio::null())
        .output()
        .unwrap();
    assert!(!out.status.success());
    assert!(String::from_utf8_lossy(&out.stderr).contains("parent PID mismatch"));
    assert!(out.stdout.is_empty());

    let out = Command::new(env!("CARGO_BIN_EXE_rcore-sidecar"))
        .env("RCORE_SIDECAR_PARENT_PID", "invalid")
        .args(["--parent-pid", &std::process::id().to_string()])
        .stdin(Stdio::null())
        .output()
        .unwrap();
    assert!(out.status.success(), "{:?}", out.stderr);
    let out = Command::new(env!("CARGO_BIN_EXE_rcore-sidecar"))
        .env("RCORE_SIDECAR_PARENT_PID", std::process::id().to_string())
        .args(["--parent-pid", "2147483647"])
        .stdin(Stdio::null())
        .output()
        .unwrap();
    assert!(!out.status.success());
    assert!(String::from_utf8_lossy(&out.stderr).contains("parent PID mismatch"));
}

#[cfg(feature = "sidecar-model")]
#[test]
#[cfg_attr(
    not(sidecar_test_model),
    ignore = "requires RCORE_SIDECAR_TEST_MODEL_DIR"
)]
fn real_model_stdout_and_microbatch() {
    use base64::{engine::general_purpose::STANDARD, Engine};
    use serde_json::json;
    let path = std::env::var("RCORE_SIDECAR_TEST_MODEL_DIR").expect("set model dir");
    let config = |batch| json!({"method":"configure","params":{"model_path":path,"model_file":"model-int8.onnx","truncate_dim":256,"device":"cpu","micro_batch":batch}});
    let texts = vec![
        "Получить значение".to_string(),
        "abc".repeat(400),
        "another method".to_string(),
    ];
    let request = json!({"method":"embed","params":{"texts":texts,"role":"document"}});
    let requests = [
        config(1),
        request.clone(),
        config(4),
        request,
        json!({"method":"configure","params":{"model_path":path,"intra_threads":100000}}),
        json!({"method":"info"}),
        json!({"method":"configure","params":{"model_path":"missing"}}),
    ];
    let mut child = Command::new(env!("CARGO_BIN_EXE_rcore-sidecar"))
        .stdin(Stdio::piped())
        .stdout(Stdio::piped())
        .stderr(Stdio::piped())
        .spawn()
        .unwrap();
    let mut stdin = child.stdin.take().unwrap();
    for r in requests {
        writeln!(stdin, "{r}").unwrap();
    }
    drop(stdin);
    let output = child.wait_with_output().unwrap();
    assert!(output.status.success());
    let lines: Vec<Value> = String::from_utf8(output.stdout)
        .unwrap()
        .lines()
        .map(|l| serde_json::from_str(l).unwrap())
        .collect();
    assert_eq!(lines.len(), 7);
    for line in &lines[..4] {
        assert_eq!(line["ok"], true, "{line}");
    }
    assert_eq!(lines[4]["error"]["code"], "invalid_config");
    assert_eq!(lines[5]["result"]["model"], lines[2]["result"]);
    assert_eq!(lines[6]["error"]["code"], "model_load_failed");
    assert_eq!(lines[5]["result"]["model"]["inference_batch_size"], 4);
    assert_eq!(lines[5]["result"]["model"]["query_batch_size"], 1);
    assert_eq!(
        lines[0]["result"]["intra_threads"],
        (std::thread::available_parallelism().map_or(1, |n| n.get()) / 2).max(1)
    );
    assert!(String::from_utf8_lossy(&output.stderr).contains("model_load_failed"));
    let decode = |v: &Value| {
        STANDARD
            .decode(v.as_str().unwrap())
            .unwrap()
            .chunks_exact(4)
            .map(|b| f32::from_le_bytes(b.try_into().unwrap()) as f64)
            .collect::<Vec<_>>()
    };
    for (one, mixed) in lines[1]["result"]["vectors"]
        .as_array()
        .unwrap()
        .iter()
        .zip(lines[3]["result"]["vectors"].as_array().unwrap())
    {
        let a = decode(one);
        let b = decode(mixed);
        assert_eq!(a.len(), 256);
        assert_eq!(b.len(), 256);
        let cosine = a.iter().zip(&b).map(|(x, y)| x * y).sum::<f64>()
            / (a.iter().map(|x| x * x).sum::<f64>() * b.iter().map(|x| x * x).sum::<f64>()).sqrt();
        assert!(cosine >= 0.995, "microbatch cosine {cosine}");
    }
}
