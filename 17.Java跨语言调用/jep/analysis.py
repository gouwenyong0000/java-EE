def count(text):
    if not isinstance(text, str) or not text:
        raise ValueError("expected non-empty text")
    return len(text)


def total(items):
    return sum(count(item) for item in items)
