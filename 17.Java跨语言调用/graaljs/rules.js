function count(text) {
    if (typeof text !== "string" || !text) {
        throw new TypeError("expected non-empty text");
    }
    return Array.from(text).length;
}

function inspect(text) {
    const size = count(text);
    return { size, accepted: size <= 5 };
}
