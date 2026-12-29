import sys


def count(text):
    return len(text)


if __name__ == "__main__":
    if len(sys.argv) != 2 or not sys.argv[1]:
        print("expected non-empty text", file=sys.stderr)
        sys.exit(2)
    print(count(sys.argv[1]))
