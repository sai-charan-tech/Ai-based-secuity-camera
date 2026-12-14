# AI Security Camera walkthrough

## Compare two fictional visits

1. Play the [20-second recording](walkthrough.mp4), then open the [local simulation](http://127.0.0.1:8080/demo/#scene).
2. Select **Owner walks in**. Watch the event log change from frame receipt to a known result.
3. Reset the scene and choose **Stranger walks in**. The animation shows a different decision and starts the cooldown.
4. In the timing example, select an unfamiliar face and use 8 seconds. Seven seconds remain. Try 15 seconds for the first eligible repeat.
5. Select a known face. No repeat alert is due, regardless of the interval.

## Follow the implementation

The [standalone example](../example.py) models one independent window. In the [local server](../backend/app.py), `/api/frame` updates the preview, `/api/alert` evaluates a submitted event and `/api/stream/feed` returns a multipart stream. A missing model, decoding problem or missing face cannot verify identity.

The Android service and camera screens are in [the client module](../android/app/src/main/java/com/example/aibasedsecuritycamera). The case study also illustrates earlier experiments. The shared server keeps the local recognition path, omits outbound email and requires opt-in for saved alert media. The browser scene makes no network calls to that server.

[Back to the project](../README.md)
