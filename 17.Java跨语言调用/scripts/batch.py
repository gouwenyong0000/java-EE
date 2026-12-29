import json
import sys

items = json.load(sys.stdin)
if not isinstance(items, list) or not all(isinstance(item, str) for item in items):
    print("expected an array of strings", file=sys.stderr)
    sys.exit(2)
print(sum(len(item) for item in items))
