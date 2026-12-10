"""CLI sanity: the command-line variant refuses to start when tools are missing."""
import os
import subprocess
import sys
from pathlib import Path

root = Path(__file__).resolve().parent.parent
env = dict(os.environ, PATH="/nonexistent")
result = subprocess.run(
    [sys.executable, str(root / "cli" / "yank-mb3-cl.py")],
    env=env, capture_output=True, text=True, input="\n",
)
assert result.returncode == 1, result.returncode
assert "Missing required tools" in result.stdout, result.stdout
print("PASS: command-line version reports missing tools and exits 1")
