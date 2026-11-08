# Message protocol

TODO — one section per message type. For each: queue, producer, consumer, fields, encoding, size limits, what happens on duplicate delivery.

The four message kinds required by the assignment:
1. New task — local app -> manager (location of input file on S3)
2. New image task — manager -> workers (URL of one image)
3. Done OCR — worker -> manager (image URL + text, or URL + error description)
4. Done — manager -> local app (S3 location of the summary file)

Plus: terminate — local app -> manager.
