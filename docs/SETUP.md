# AI Security Camera setup

## Private Flask service

1. In `backend`, create a Python 3.11 environment and run `python -m pip install -r requirements.txt`. Copy `.env.example` to `.env`. Set an operator name and a unique random password. A fresh session key is generated at startup unless configured separately.
2. For enrollment, create a private MySQL database named `camera` and an isolated application user. Apply [schema.sql](../backend/schema.sql) to that empty database. Provide the database password in your local configuration.
3. Run `python app.py` and open [the viewer](http://127.0.0.1:5000/). The server binds to loopback. A login without an enrolled model supports the preview but cannot establish an identity.
4. For an authorized test, enroll only consenting participants, collect samples, and train locally. Use the visible Android controls to start and stop a session. The API uses a signed token in a header. The browser viewer uses a separate session.
5. Photo and video storage on the server are off by default. For private testing, inspect the device’s own local recording behavior separately. Stop the app and review or erase its private test media when finished.

| Component | Code |
| --- | --- |
| Android session | [SecurityService.java](../android/app/src/main/java/com/example/aibasedsecuritycamera/SecurityService.java) |
| HTTP calls | [ApiClient.java](../android/app/src/main/java/com/example/aibasedsecuritycamera/ApiClient.java) |
| Enrollment, preview and event routes | [app.py](../backend/app.py) |
| Browser templates | [Viewer](../backend/templates) |

The prototype assumes a single operator. Its shared in-memory stream and event window do not provide multi-camera isolation.

## Android client

Open the [android](../android) directory in Android Studio. Use JDK 17 and install the compile SDK requested in the app module. Sync Gradle. From that directory run `./gradlew assembleDebug` on macOS or Linux, or `gradlew.bat assembleDebug` on Windows. The debug emulator uses `10.0.2.2:5000` for its host. Do not put a private network address, signing key or password in source control.

## Verification scope

The browser scenario and [standalone tests](../test_example.py) are the reproducible examples. A complete Android build, physical-device session and live data integration require a separate development environment.
