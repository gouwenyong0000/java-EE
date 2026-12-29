function count(text) {
    return Array.from(text).length;
}

const text = process.argv[2];
if (process.argv.length !== 3 || !text) {
    console.error("expected non-empty text");
    process.exitCode = 2;
} else {
    console.log(count(text));
}
