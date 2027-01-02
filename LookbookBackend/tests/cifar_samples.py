"""Load the original CIFAR test batches without requiring a Torch installation."""
import hashlib
import pickle
from pathlib import Path

from PIL import Image


def _read(path, expected):
    raw = path.read_bytes()
    # Verify the official torchvision fixture digest before decoding the batch.
    if hashlib.md5(raw, usedforsecurity=False).hexdigest() != expected:
        raise ValueError(f"Unexpected CIFAR fixture: {path}")
    return pickle.loads(raw, encoding="latin1")


class CifarSamples:
    def __init__(self, root: Path, classes: int):
        if classes == 10:
            base = root / "cifar-10-batches-py"
            batch = _read(base / "test_batch", "40351d587109b95175f43aff81a1287e")
            meta = _read(base / "batches.meta", "5ff9c542aee3614f3951f8cda6e48888")
            prefix = ""
        elif classes == 100:
            base = root / "cifar-100-python"
            batch = _read(base / "test", "f0ef6b0ae62326f3e7ffdfab6717acfc")
            meta = _read(base / "meta", "7973b15100ade9c7d40fb424638fde48")
            prefix = "fine_"
        else:
            raise ValueError("Expected CIFAR-10 or CIFAR-100")
        self.classes = meta[prefix + "label_names"]
        self.targets = batch[prefix + "labels"]
        self.images = batch["data"].reshape(-1, 3, 32, 32).transpose(0, 2, 3, 1)

    def __getitem__(self, index):
        return Image.fromarray(self.images[index]), self.targets[index]
