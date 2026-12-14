# AI Security Camera

[![AI Security Camera workflow](docs/flow.svg)](docs/walkthrough.mp4)

[Watch the 20-second walkthrough](docs/walkthrough.mp4) · [Run locally](#run-locally) · [Guided tour](docs/WALKTHROUGH.md) · [Setup and architecture](docs/SETUP.md)

## A live preview and an alert are different events

The phone sends JPEG frames to a local viewer. A separate request checks an event against the enrolled profiles. The demo shows why a successful upload alone cannot tell the operator who appeared.

## Run locally

From the repository root, run this command with Python 3.10 or later.

```sh
python -m http.server 8080 --bind 127.0.0.1
```

Open [the interactive demo](http://127.0.0.1:8080/demo/). Compare **Owner walks in** and **Stranger walks in**. In the separate timing example, move the second event from 8 s to 15 s.

The standalone example and its tests also work without third-party packages.

```sh
python example.py
python -m unittest -v test_example
```

## Screen tour

<p align="center">
  <img alt="Dashboard illustration" width="23%" src="demo/assets/projects/ai-security-camera/02-dashboard.svg" />
  <img alt="Camera illustration" width="23%" src="demo/assets/projects/ai-security-camera/05-camera.svg" />
  <img alt="Videos illustration" width="23%" src="demo/assets/projects/ai-security-camera/07-videos.svg" />
</p>

The gallery uses reconstructed interfaces and sample states. Open **Tour screens** in the demo for the full sequence and use the arrow keys to move between screens.

## Code and architecture

| Path | What to look for |
| --- | --- |
| [demo/index.html](demo/index.html) | Interactive case study, local scenario controls and visual walkthrough |
| [android/app/src/main](android/app/src/main) | Native screens, app resources and network client |
| [backend/app.py](backend/app.py) | Flask handlers and application logic |
| [backend/schema.sql](backend/schema.sql) | Empty owner table definition |
| [example.py](example.py) | Standalone example of one decision in the project |
| [test_example.py](test_example.py) | Boundary and behavior tests |
| [Architecture diagrams](demo/assets/projects/ai-security-camera) | Original design views, including earlier prototype features |

The browser simulation never starts a camera or emails anyone. The separate native prototype requires a private local configuration and consented test inputs.

[Integration guide](docs/SETUP.md) · [Security and data](SECURITY.md) · [Portfolio](https://github.com/sai-charan-tech/portfolio) · [J. Sai Charan Teja](https://github.com/sai-charan-tech)
