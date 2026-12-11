"""Writes model.onnx beside the weights of a Veil model, for complydoc4j-onnx to read.

    python scripts/export_onnx.py <model folder> [<model folder>/model.onnx]

The folder is what `complydoc download-model veil-instructions-mini` (or `veil-mini`) fetched. It needs torch,
transformers and onnx. Run it once per model; the Java side never downloads anything and never needs Python.
"""
import sys
from pathlib import Path

import torch
from transformers import AutoModelForSequenceClassification, AutoModelForTokenClassification, AutoConfig

src = Path(sys.argv[1])
out = Path(sys.argv[2]) if len(sys.argv) > 2 else src / "model.onnx"
architecture = (AutoConfig.from_pretrained(src, local_files_only=True).architectures or [""])[0]
loader = AutoModelForTokenClassification if "TokenClassification" in architecture else AutoModelForSequenceClassification
model = loader.from_pretrained(src, local_files_only=True).float().eval()
ids = torch.randint(5, 1000, (2, 64))
mask = torch.ones_like(ids)
axes = {"input_ids": {0: "batch", 1: "seq"}, "attention_mask": {0: "batch", 1: "seq"}, "logits": {0: "batch"}}
if loader is AutoModelForTokenClassification:
    axes["logits"] = {0: "batch", 1: "seq"}
torch.onnx.export(model, (ids, mask), str(out), input_names=["input_ids", "attention_mask"], output_names=["logits"],
                  dynamic_axes=axes, opset_version=17, dynamo=False)
print("wrote", out)
