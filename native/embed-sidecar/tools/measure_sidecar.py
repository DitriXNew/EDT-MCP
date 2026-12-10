# SPDX-License-Identifier: AGPL-3.0-or-later
"""Measure the shipped binary on real docs and queries, alternating run order."""
import argparse
import base64
import ctypes
import json
import os
from pathlib import Path
import random
import subprocess
import sys
import time

import numpy as np
import yaml

def cpu_percent():
    def tick():
        vals = [ctypes.c_ulonglong() for _ in range(3)]
        if not ctypes.windll.kernel32.GetSystemTimes(*(ctypes.byref(v) for v in vals)):
            raise OSError("GetSystemTimes")
        return [v.value for v in vals]
    a = tick()
    time.sleep(.5)
    b = tick()
    idle, kernel, user = [y-x for x,y in zip(a,b)]
    return round(100*(1-idle/(kernel+user)), 1)

class Sidecar:
    def __init__(self, args, model, sessions=1, threads=4, micro=1):
        self.proc = subprocess.Popen([str(args.sidecar.resolve())],
            env={**os.environ, "RCORE_SIDECAR_PARENT_PID": str(os.getpid())},
            stdin=subprocess.PIPE, stdout=subprocess.PIPE, encoding="utf-8")
        try:
            self.call("configure", dict(model_path=str(args.model_dir.resolve()),
                model_file=model, sessions=sessions, intra_threads=threads,
                micro_batch=micro, truncate_dim=256, max_length=512,
                query_prefix="search_query: ", document_prefix="search_document: "))
        except BaseException:
            self.close()
            raise
    def call(self, method, params=None):
        self.proc.stdin.write(json.dumps(dict(method=method, params=params), ensure_ascii=False)+"\n")
        self.proc.stdin.flush()
        reply = json.loads(self.proc.stdout.readline())
        if not reply["ok"]:
            raise RuntimeError(reply["error"])
        return reply["result"]
    def embed(self, texts, role):
        r = self.call("embed", dict(texts=texts, role=role))
        v = np.array([np.frombuffer(base64.b64decode(s), dtype="<f4") for s in r["vectors"]])
        assert v.shape == (len(texts), 256) and np.isfinite(v).all()
        assert np.allclose(np.linalg.norm(v, axis=1), 1, atol=1e-5)
        return v
    def close(self):
        self.proc.stdin.close()
        self.proc.wait()
    def __enter__(self):
        return self
    def __exit__(self, *exc):
        self.close()

def cos(a,b):
    a,b = a.astype(np.float64), b.astype(np.float64)
    return (a*b).sum(axis=1)/np.linalg.norm(a,axis=1)/np.linalg.norm(b,axis=1)

def stats(v):
    return dict(min=float(v.min()), p05=float(np.percentile(v,5)),
        median=float(np.median(v)), mean=float(v.mean()), max=float(v.max()))

def log(**data):
    print(json.dumps(data), flush=True)

def chunks(docs, n=32):
    return [docs[i:i+n] for i in range(0,len(docs),n)]

def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("sidecar",type=Path)
    p.add_argument("model_dir",type=Path)
    p.add_argument("source",type=Path)
    p.add_argument("harness",type=Path)
    p.add_argument("--count",type=int,default=128)
    p.add_argument("--phase",choices=["quality","speed"],required=True)
    p.add_argument("--models",nargs="+",default=["model.onnx","model-weight8.onnx","model-static8.onnx","model-int8.onnx"])
    a=p.parse_args()
    sys.path.insert(0,str(a.harness))
    from bench.docs import load_corpus,embed_text
    rng=random.Random(1129)
    jet=load_corpus("jet")
    speed=[embed_text(d,"pwsd") for d in rng.sample(jet,2000)[:a.count]]
    if a.phase=="quality":
        from sentence_transformers import SentenceTransformer
        import torch
        # 200 real method texts, including 5 long concatenations of real descriptions.
        docs=[]
        source_docs=[jet,load_corpus("irp"),load_corpus("erp5k")]
        for pool,n in zip(source_docs,(70,65,65)):
            docs.extend(embed_text(d,"pwsd") for d in rng.sample(pool,n))
        descriptions=[d["description"] for pool in source_docs for d in pool if len(d["description"])>150]
        for i in range(5):
            docs[i]+="\n"+"\n".join(rng.sample(descriptions,20))
        queries=[item[lang] for file in ("en.yaml","erp.yaml")
                 for item in yaml.safe_load((a.harness/"intents"/file).read_text(encoding="utf-8"))
                 for lang in ("ru","en") if item.get(lang)]
        torch.set_num_threads(4)
        st=SentenceTransformer(str(a.source),local_files_only=True)
        st.max_seq_length=512
        ref={}
        for role, texts in (("document",docs),("query",queries)):
            prefix="search_"+role+": "
            v=st.encode([prefix+t for t in texts],prompt="",normalize_embeddings=True,
                        batch_size=8,show_progress_bar=False)[:,:256]
            ref[role]=v/np.linalg.norm(v,axis=1,keepdims=True)
            log(role=role,count=len(texts),long_count=sum(len(st.tokenizer.encode(prefix+t,truncation=False))>512 for t in texts))
        del st
        for model in a.models:
            try:
                with Sidecar(a,model) as sc:
                    for role,texts in (("document",docs),("query",queries)):
                        v=np.concatenate([sc.embed(c,role) for c in chunks(texts)])
                        # Probe exact equality in different positions across distinct lengths.
                        indexes=[0,1,2,11,31,43,65,88,100,150]
                        indexes=[i for i in indexes if i<len(texts)]
                        alone=np.concatenate([sc.embed([texts[i]],role) for i in indexes])
                        log(model=model,role=role,bytes=(a.model_dir/model).stat().st_size,
                            reference=stats(cos(v,ref[role])),alone_batch=stats(cos(alone,v[indexes])),
                            byte_equal=bool(np.array_equal(alone,v[indexes])))
                        if role=="document":
                            singleton_docs=v
                # Probe cross-slot identity as well as within a single session.
                # Use a thread budget valid even on low-core machines.
                with Sidecar(a,model,sessions=2,threads=1) as sc:
                    for role,texts in (("document",docs),("query",queries)):
                        v=np.concatenate([sc.embed(c,role) for c in chunks(texts)])
                        indexes=[i for i in (0,1,2,11,31,43,65,88,100,150) if i<len(texts)]
                        alone=np.concatenate([sc.embed([texts[i]],role) for i in indexes])
                        log(model=model,role=role,sessions=2,
                            alone_batch=stats(cos(alone,v[indexes])),
                            byte_equal=bool(np.array_equal(alone,v[indexes])))
                with Sidecar(a,model,micro=4) as sc:
                    v=np.concatenate([sc.embed(c,"document") for c in chunks(docs)])
                    alone=singleton_docs
                    log(model=model,micro=4,alone_batch=stats(cos(v,alone)),
                        max_abs=float(np.max(np.abs(v-alone))),byte_equal=bool(np.array_equal(v,alone)))
            except Exception as e:
                log(model=model,error=str(e))
    else:
        def run(model,sessions,threads,micro):
            before=cpu_percent()
            try:
                with Sidecar(a,model,sessions,threads,micro) as sc:
                    sc.embed(speed[:min(32,len(speed))],"document")
                    load=cpu_percent()
                    start=time.perf_counter()
                    for c in chunks(speed): sc.embed(c,"document")
                    elapsed=time.perf_counter()-start
                log(model=model,sessions=sessions,threads=threads,micro=micro,
                    cpu_before=before,cpu_before_timing=load,count=len(speed),
                    seconds=elapsed,docs_s=len(speed)/elapsed,erp_minutes=94438*elapsed/len(speed)/60)
            except Exception as e:
                log(model=model,sessions=sessions,threads=threads,micro=micro,cpu_before=before,error=str(e))
        for _ in range(2):
            for model in a.models: run(model,1,4,1)
        for _ in range(2):
            for n,t,b in ((1,4,1),(2,4,1),(3,2,1),(4,2,1),(1,4,4)):
                run("model-int8.onnx",n,t,b)

if __name__=="__main__":
    main()
