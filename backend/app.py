"""Local camera prototype. Run only on loopback with consented test inputs."""
import base64
import hmac
import json
import os
import re
import secrets
import threading
import time
from collections import deque, defaultdict
from datetime import datetime
from functools import wraps

import cv2 as cv
import numpy as np
import pymysql
import pymysql.cursors
from dotenv import load_dotenv
from flask import (Flask, Response, request, jsonify, session, redirect, url_for,
                   render_template, send_file)
from itsdangerous import URLSafeTimedSerializer, BadData
from werkzeug.utils import secure_filename

load_dotenv()
BASE_DIR = os.path.join(os.path.dirname(os.path.abspath(__file__)), "runtime")
ALERT_DIR = os.path.join(BASE_DIR, "alerts")
SAMPLES_DIR = os.path.join(BASE_DIR, "samples")
MODEL_PATH = os.path.join(BASE_DIR, "classifier.xml")
LABEL_MAP_PATH = os.path.join(BASE_DIR, "label_map.json")
HAAR_PATH = os.path.join(cv.data.haarcascades, "haarcascade_frontalface_default.xml")
for folder in (ALERT_DIR, SAMPLES_DIR):
    os.makedirs(folder, exist_ok=True)

USERNAME = os.getenv("CAMERA_USER", "").lower()
PASSWORD = os.getenv("CAMERA_PASSWORD", "")
DB_CONFIG = dict(host=os.getenv("DB_HOST", "127.0.0.1"), user=os.getenv("DB_USER", "camera"),
                 password=os.getenv("DB_PASSWORD", ""), database=os.getenv("DB_NAME", "camera"),
                 autocommit=True, charset="utf8mb4")
app = Flask(__name__)
app.secret_key = os.getenv("SESSION_SECRET") or secrets.token_urlsafe(48)
app.config.update(SESSION_COOKIE_HTTPONLY=True, SESSION_COOKIE_SAMESITE="Strict",
                  MAX_CONTENT_LENGTH=26 * 1024 * 1024)
tokens = URLSafeTimedSerializer(app.secret_key, salt="camera-session")


def require_auth(fn):
    @wraps(fn)
    def guarded(*args, **kwargs):
        if session.get("user") and session["user"] == USERNAME:
            return fn(*args, **kwargs)
        try:
            user = tokens.loads(request.headers.get("X-Auth-Token", ""), max_age=8*3600)
        except BadData:
            user = None
        if not USERNAME or user != USERNAME:
            return jsonify(success=False, message="Sign in to continue."), 401
        return fn(*args, **kwargs)
    return guarded


def credentials_match(user, password):
    return bool(USERNAME and PASSWORD and isinstance(user, str) and isinstance(password, str)
                and hmac.compare_digest(user.lower().encode(), USERNAME.encode())
                and hmac.compare_digest(password.encode(), PASSWORD.encode()))


@app.post("/api/login")
def api_login():
    data = request.get_json(silent=True)
    if isinstance(data, dict) and credentials_match(data.get("username"), data.get("password")):
        return jsonify(success=True, token=tokens.dumps(USERNAME))
    return jsonify(success=False, message="Invalid credentials"), 401


KNOWN_MAX, KNOWN_VOTE_MIN, MIN_MARGIN = 72, 3, 10.0
MAX_VIDEO_MB = 25
MIN_DETECT_W = MIN_DETECT_H = 80
STREAM_JPEG_QUALITY = 72
MIN_FRAME_GAP, STALE_THRESHOLD = 0.04, 1.0
frame_lock, event_lock = threading.Lock(), threading.Lock()
_new_frame_event = threading.Event()
frame_buffer = deque(maxlen=1)
latest_frame = None
last_event = float("-inf")
_cascade_local = threading.local()
_clahe_shared = cv.createCLAHE(clipLimit=2.0, tileGridSize=(8, 8))
_name_cache = {}
_name_cache_lock = threading.Lock()
_recognizer_lock = threading.RLock()
recognizer = None
label_map = {}


def _db():
    return pymysql.connect(**DB_CONFIG)


def _get_cascade():
    if not hasattr(_cascade_local, 'cascade'):
        path = HAAR_PATH if os.path.exists(HAAR_PATH) else \
               cv.data.haarcascades + "haarcascade_frontalface_default.xml"
        c = cv.CascadeClassifier(path)
        if c.empty():
            pass
        _cascade_local.cascade = c
    return _cascade_local.cascade


def normalize_face(gray_roi: np.ndarray) -> np.ndarray:
    if gray_roi is None or gray_roi.size == 0:
        return np.zeros((200, 200), dtype=np.uint8)
    img = cv.resize(gray_roi, (200, 200))
    img = cv.bilateralFilter(img, d=7, sigmaColor=45, sigmaSpace=45)
    img = _clahe_shared.apply(img)
    mn, mx = int(img.min()), int(img.max())
    if mx > mn:
        img = np.clip(
            (img.astype(np.int32) - mn) * 255 // (mx - mn),
            0, 255
        ).astype(np.uint8)
    return img


def _safe_detect_faces(gray_img, is_dark=False):
    if gray_img is None:
        return []
    h, w = gray_img.shape[:2]
    if w < MIN_DETECT_W or h < MIN_DETECT_H:
        return []
    cascade = _get_cascade()
    if cascade.empty():
        return []
    detect_img = gray_img
    if is_dark:
        inv_gamma  = 1.0 / 1.8
        table      = np.array([((i / 255.0) ** inv_gamma) * 255 for i in range(256)], dtype=np.uint8)
        detect_img = cv.LUT(gray_img, table)
        tmp_clahe  = cv.createCLAHE(clipLimit=3.0, tileGridSize=(8, 8))
        detect_img = tmp_clahe.apply(detect_img)
    min_neigh = 4 if is_dark else 5
    for scale in [1.05, 1.1, 1.15, 1.2]:
        try:
            faces = cascade.detectMultiScale(
                detect_img, scaleFactor=scale, minNeighbors=min_neigh,
                minSize=(50, 50), flags=cv.CASCADE_SCALE_IMAGE)
            if len(faces) > 0:
                return faces
        except cv.error:
            continue
        except Exception as e:
            pass
            return []
    return []


def _get_owner_name(owner_id: int) -> str:
    with _name_cache_lock:
        cached = _name_cache.get(owner_id)
    if cached:
        return cached
    conn = None
    try:
        conn = _db()
        cur  = conn.cursor()
        cur.execute("SELECT name FROM owner_details WHERE owner_id = %s LIMIT 1", (owner_id,))
        row = cur.fetchone()
        if row and row[0]:
            name = str(row[0]).strip()
            with _name_cache_lock:
                _name_cache[owner_id] = name
            return name
    except Exception as e:
        pass
    finally:
        if conn:
            try: conn.close()
            except Exception: pass
    fallback = label_map.get(owner_id)
    if fallback:
        with _name_cache_lock:
            _name_cache[owner_id] = fallback
        return fallback
    generic = f"Owner_{owner_id}"
    with _name_cache_lock:
        _name_cache[owner_id] = generic
    return generic


def _invalidate_name_cache():
    with _name_cache_lock:
        _name_cache.clear()


def _load_label_map():
    global label_map
    if os.path.exists(LABEL_MAP_PATH):
        with open(LABEL_MAP_PATH, "r") as f:
            label_map = {int(k): v for k, v in json.load(f).items()}
        pass
    else:
        label_map = {}


def _load_recognizer():
    global recognizer
    if os.path.exists(MODEL_PATH):
        r = cv.face.LBPHFaceRecognizer_create()
        r.read(MODEL_PATH)
        with _recognizer_lock:
            recognizer = r
        pass
    else:
        with _recognizer_lock:
            recognizer = None
        pass
    _load_label_map()
    _invalidate_name_cache()


def _predict_face_v6(rec, gray_roi):
    h, w = gray_roi.shape[:2]
    if h < 20 or w < 20:
        return 9999.0, -1, False
    crops   = []
    shift_h = max(1, int(h * 0.08))
    shift_w = max(1, int(w * 0.08))
    offsets = [(0, 0), (-shift_h, 0), (shift_h, 0), (0, -shift_w), (0, shift_w)]
    for dy, dx in offsets:
        y1 = max(0, dy if dy > 0 else 0)
        y2 = min(h, h + dy if dy < 0 else h)
        x1 = max(0, dx if dx > 0 else 0)
        x2 = min(w, w + dx if dx < 0 else w)
        if (y2 - y1) >= 20 and (x2 - x1) >= 20:
            crops.append(gray_roi[y1:y2, x1:x2])
        else:
            crops.append(gray_roi)
    all_preds = []
    for crop in crops:
        try:
            lbl, dist = rec.predict(normalize_face(crop))
            all_preds.append((int(lbl), float(dist)))
        except Exception as e:
            pass
    if not all_preds:
        return 9999.0, -1, False
    label_dists = defaultdict(list)
    for lbl, dist in all_preds:
        label_dists[lbl].append(dist)
    scored = sorted(
        [(lbl, len(dists), float(np.mean(dists))) for lbl, dists in label_dists.items()],
        key=lambda x: (-x[1], x[2])
    )
    best_lbl, best_votes, best_mean = scored[0]
    pass
    if best_mean > KNOWN_MAX:
        pass
        return best_mean, best_lbl, False
    if best_votes < KNOWN_VOTE_MIN:
        pass
        return best_mean, best_lbl, False
    if len(scored) > 1:
        _, _, runner_mean = scored[1]
        margin = runner_mean - best_mean
        if margin < MIN_MARGIN:
            pass
            return best_mean, best_lbl, False
    pass
    return best_mean, best_lbl, True


def _check_face_known(jpeg):
    with _recognizer_lock:
        rec = recognizer
    if rec is None:
        return True, "NO_MODEL", 0.0
    try:
        arr = np.frombuffer(jpeg, dtype=np.uint8)
        img = cv.imdecode(arr, cv.IMREAD_COLOR)
        if img is None:
            return True, "DECODE_ERROR", 0.0
        h_img, w_img = img.shape[:2]
        frame_area   = h_img * w_img
        gray         = cv.cvtColor(img, cv.COLOR_BGR2GRAY)
        brightness   = float(np.mean(gray))
        is_dark      = brightness < 80
        faces = _safe_detect_faces(gray, is_dark=False)
        if len(faces) == 0 and is_dark:
            faces = _safe_detect_faces(gray, is_dark=True)
        if len(faces) == 0:
            return True, "NO_FACE", 0.0
        for (x, y, w, h) in faces:
            if (w * h) < frame_area * 0.003:
                continue
            x1 = max(0, x);  y1 = max(0, y)
            x2 = min(w_img, x + w);  y2 = min(h_img, y + h)
            if (x2 - x1) < 20 or (y2 - y1) < 20:
                continue
            roi = gray[y1:y2, x1:x2]
            best_dist, best_lbl, is_confident = _predict_face_v6(rec, roi)
            pass
            if is_confident and best_lbl >= 0:
                name = _get_owner_name(best_lbl)
                pass
                return True, name, best_dist
            pass
            return False, "UNKNOWN", best_dist
        return True, "NO_VALID_FACE", 0.0
    except Exception as e:
        pass
        return True, "ERROR", 0.0


def _build_blank_frame():
    global _blank_frame
    blank = np.zeros((480, 640, 3), dtype=np.uint8)
    cv.putText(blank, "Waiting for camera...", (120, 230),
               cv.FONT_HERSHEY_SIMPLEX, 1.0, (80, 80, 80), 2)
    cv.putText(blank, "Start stream on your phone", (100, 270),
               cv.FONT_HERSHEY_SIMPLEX, 0.7, (60, 60, 60), 1)
    _, buf = cv.imencode(".jpg", blank, [cv.IMWRITE_JPEG_QUALITY, STREAM_JPEG_QUALITY])
    _blank_frame = buf.tobytes()


def _mjpeg_generator():
    last_sent_ts = 0.0
    while True:
        _new_frame_event.wait(timeout=0.5)
        _new_frame_event.clear()
        now = time.monotonic()
        gap = MIN_FRAME_GAP - (now - last_sent_ts)
        if gap > 0:
            time.sleep(gap)
        with frame_lock:
            frame = latest_frame
            if frame_buffer:
                if time.time() - frame_buffer[-1][0] > STALE_THRESHOLD:
                    frame = None
            else:
                frame = None
        payload      = frame if frame is not None else _blank_frame
        last_sent_ts = time.monotonic()
        yield (
            b"--frame\r\n"
            b"Content-Type: image/jpeg\r\n"
            b"Content-Length: " + str(len(payload)).encode() + b"\r\n\r\n" +
            payload + b"\r\n"
        )


def _parse_ts_from_filename(filename):
    m = re.search(r'(\d{4})(\d{2})(\d{2})_(\d{2})(\d{2})(\d{2})', filename)
    if m:
        Y, Mo, D, H, Mi, S = m.groups()
        return f"{Y}-{Mo}-{D} {H}:{Mi}:{S}"
    return filename


def _video_duration_seconds(path):
    try:
        cap = cv.VideoCapture(path)
        fps = cap.get(cv.CAP_PROP_FPS) or 10
        fc  = cap.get(cv.CAP_PROP_FRAME_COUNT)
        cap.release()
        return max(0, int(fc / fps))
    except Exception: return 0


def _fmt_duration(s):
    return f"{s // 60:02d}:{s % 60:02d}"


def _read_jpeg_from_request():
    ct = request.content_type or ""
    if "image/jpeg" in ct and request.data:
        return request.data
    for field in ("frame", "image", "snapshot"):
        if field in request.files:
            return request.files[field].read()
    for field in ("frame", "image", "snapshot"):
        if field in request.form:
            try: return base64.b64decode(request.form[field])
            except Exception: pass
    return None


@app.route("/", methods=["GET", "POST"])
def login_page():
    if request.method == "POST":
        u = request.form.get("username", "")
        p = request.form.get("password", "")
        if credentials_match(u, p):
            session["user"] = u
            return redirect(url_for("home_page"))
        return render_template("login.html", error="Invalid Credentials")
    return render_template("login.html")


@app.route("/home")
@require_auth
def home_page():
    return render_template("index.html")


@app.route("/logout")
def logout():
    session.clear()
    return redirect(url_for("login_page"))


@app.route("/video_feed")
@require_auth
def video_feed():
    resp = Response(_mjpeg_generator(),
                    mimetype="multipart/x-mixed-replace; boundary=frame")
    resp.headers["X-Accel-Buffering"] = "no"
    resp.headers["Cache-Control"]     = "no-cache, no-store"
    return resp


@app.route("/api/stream/feed")
@require_auth
def api_stream_feed():
    resp = Response(_mjpeg_generator(),
                    mimetype="multipart/x-mixed-replace; boundary=frame")
    resp.headers["X-Accel-Buffering"] = "no"
    resp.headers["Cache-Control"]     = "no-cache, no-store"
    return resp



def _send_file_partial(path, mimetype):
    return send_file(path, mimetype=mimetype, conditional=True)


@app.post("/api/frame")
@app.post("/api/stream/push")
@require_auth
def accept_frame():
    global latest_frame
    jpeg = _read_jpeg_from_request()
    if not jpeg or not jpeg.startswith(bytes([255, 216])) or len(jpeg) > 4 * 1024 * 1024:
        return jsonify(success=False, message="JPEG required"), 400
    with frame_lock:
        latest_frame = jpeg
        frame_buffer.append((time.time(), jpeg))
    _new_frame_event.set()
    return "", 204


@app.post("/api/alert")
@require_auth
def review_frame():
    global last_event
    jpeg = _read_jpeg_from_request()
    if not jpeg or not jpeg.startswith(bytes([255, 216])) or len(jpeg) > 4 * 1024 * 1024:
        return jsonify(success=False, message="JPEG required"), 400
    known, label, _ = _check_face_known(jpeg)
    if label in {"NO_MODEL", "NO_VALID_FACE", "NO_FACE", "ERROR", "DECODE_ERROR"}:
        return jsonify(success=False, known=False, label=label, alert=False, evaluated=False)
    if known:
        return jsonify(success=True, known=True, label=label, alert=False, evaluated=True)
    with event_lock:
        now = time.monotonic()
        allowed = now - last_event >= 15
        if allowed:
            last_event = now
            if os.getenv("SAVE_ALERT_PHOTOS") == "1":
                name = datetime.now().strftime("phone_alert_%Y%m%d_%H%M%S.jpg")
                with open(os.path.join(ALERT_DIR, name), "wb") as fp:
                    fp.write(jpeg)
    return jsonify(success=True, known=False, label="UNKNOWN", alert=allowed, evaluated=True)


@app.get("/api/status")
@require_auth
def api_status():
    with frame_lock:
        streaming = bool(frame_buffer and time.time() - frame_buffer[-1][0] < STALE_THRESHOLD)
    files = os.listdir(ALERT_DIR)
    return jsonify(server="online", stream=streaming, model_trained=recognizer is not None,
                   alarm=False, alert_photos=sum(p.endswith(".jpg") for p in files),
                   alert_videos=sum(p.endswith((".mp4", ".avi")) for p in files))


@app.route("/api/alerts/photos")
@require_auth
def api_list_photos():
    files = [{"filename": f, "timestamp": _parse_ts_from_filename(f),
               "url": f"/api/alerts/photos/{f}"}
             for f in sorted(os.listdir(ALERT_DIR), reverse=True)
             if f.lower().endswith(".jpg")]
    return jsonify({"photos": files, "count": len(files)})


@app.route("/api/alerts/photos/<path:filename>")
@require_auth
def api_serve_photo(filename):
    path = os.path.join(ALERT_DIR, os.path.basename(filename))
    if not os.path.exists(path):
        return jsonify({"error": "not found"}), 404
    return send_file(path, mimetype="image/jpeg")


@app.route("/api/alerts/photos/all", methods=["DELETE"])
@require_auth
def api_delete_all_photos():
    deleted = 0
    for f in os.listdir(ALERT_DIR):
        if f.lower().endswith(".jpg"):
            os.remove(os.path.join(ALERT_DIR, f)); deleted += 1
    return jsonify({"success": True, "deleted": deleted})


@app.route("/api/alerts/photos/<path:filename>", methods=["DELETE"])
@require_auth
def api_delete_photo(filename):
    path = os.path.join(ALERT_DIR, os.path.basename(filename))
    if os.path.exists(path): os.remove(path)
    return jsonify({"success": True})


@app.route("/api/alerts/videos")
@require_auth
def api_list_videos():
    files = []
    for f in sorted(os.listdir(ALERT_DIR), reverse=True):
        if f.lower().endswith((".mp4", ".avi")):
            p = os.path.join(ALERT_DIR, f)
            files.append({"filename": f, "timestamp": _parse_ts_from_filename(f),
                          "url": f"/api/alerts/videos/{f}",
                          "size_mb": str(round(os.path.getsize(p)/(1024*1024), 1)),
                          "duration": _fmt_duration(_video_duration_seconds(p))})
    return jsonify({"videos": files, "count": len(files)})


@app.route("/api/alerts/videos/upload", methods=["POST"])
@require_auth
def api_upload_video():
    if os.getenv("SAVE_ALERT_VIDEOS") != "1":
        return jsonify(success=False, message="Video storage is disabled."), 403
    if "video" not in request.files:
        return jsonify({"success": False, "message": "No video file"}), 400
    file     = request.files["video"]
    filename = secure_filename(file.filename or "")
    if not filename.lower().endswith((".mp4", ".avi")):
        return jsonify({"success": False, "message": "Only .mp4 or .avi accepted"}), 400
    file.seek(0, 2); size_mb = file.tell()/(1024*1024); file.seek(0)
    if size_mb > MAX_VIDEO_MB:
        return jsonify({"success": False,
                        "message": f"File too large ({size_mb:.1f} MB, max {MAX_VIDEO_MB} MB)"}), 413
    save_path = os.path.join(ALERT_DIR, filename)
    if os.path.exists(save_path):
        base, ext = os.path.splitext(filename)
        save_path = os.path.join(ALERT_DIR, f"{base}_dup{ext}")
    try:
        file.save(save_path)
        return jsonify({"success": True, "filename": os.path.basename(save_path),
                        "size_mb": round(size_mb, 1)})
    except Exception as e:
        return jsonify({"success": False, "message": "Local service error"}), 500


@app.route("/api/alerts/videos/<path:filename>")
@require_auth
def api_serve_video(filename):
    path = os.path.join(ALERT_DIR, os.path.basename(filename))
    if not os.path.exists(path):
        return jsonify({"error": "not found"}), 404
    mime = "video/mp4" if filename.lower().endswith(".mp4") else "video/x-msvideo"
    return _send_file_partial(path, mime)


@app.route("/api/alerts/videos/all", methods=["DELETE"])
@require_auth
def api_delete_all_videos():
    deleted = 0
    for f in os.listdir(ALERT_DIR):
        if f.lower().endswith((".mp4", ".avi")):
            os.remove(os.path.join(ALERT_DIR, f)); deleted += 1
    return jsonify({"success": True, "deleted": deleted})


@app.route("/api/alerts/videos/<path:filename>", methods=["DELETE"])
@require_auth
def api_delete_video(filename):
    path = os.path.join(ALERT_DIR, os.path.basename(filename))
    if os.path.exists(path): os.remove(path)
    return jsonify({"success": True})


@app.route("/api/register", methods=["POST"])
@require_auth
def api_register():
    d     = request.get_json(silent=True) or {}
    name  = d.get("name",  "").strip()
    phone = d.get("phone", "").strip()
    email = d.get("email", "").strip()
    if not all([name, phone, email]):
        return jsonify({"success": False, "message": "name, phone, email required"}), 400
    conn = None
    try:
        conn = _db(); cur = conn.cursor()
        cur.execute("SELECT owner_id FROM owner_details WHERE phone = %s", (phone,))
        row = cur.fetchone()
        if row:
            _invalidate_name_cache()
            return jsonify({"success": True, "owner_id": row[0], "message": "Already registered"})
        cur.execute(
            "INSERT INTO owner_details (name, phone, email, sample_status) VALUES (%s,%s,%s,'No')",
            (name, phone, email))
        conn.commit(); oid = cur.lastrowid
        _invalidate_name_cache()
        return jsonify({"success": True, "owner_id": oid})
    except Exception as e:
        return jsonify({"success": False, "message": "Local service error"}), 500
    finally:
        if conn:
            try: conn.close()
            except Exception: pass


@app.route("/api/capture_sample", methods=["POST"])
@require_auth
def api_capture_sample():
    owner_id_raw = request.form.get("owner_id", "").strip()
    phone        = request.form.get("phone",    "").strip()
    try:
        count = int(request.form.get("count", 0))
    except ValueError:
        return jsonify(success=False, message="Invalid count"), 400
    raw = None
    for field in ("image", "frame", "snapshot"):
        if field in request.files:
            raw = request.files[field].read(); break
    if raw is None:
        raw = _read_jpeg_from_request()
    if not raw:
        return jsonify({"success": False, "message": "No image data"}), 400
    arr        = np.frombuffer(raw, np.uint8)
    gray       = cv.imdecode(arr, cv.IMREAD_GRAYSCALE)
    if gray is None:
        return jsonify({"success": False, "message": "Image decode failed"}), 400
    brightness = float(np.mean(gray))
    is_dark    = brightness < 80
    faces      = _safe_detect_faces(gray, is_dark=False)
    if len(faces) == 0 and is_dark:
        faces = _safe_detect_faces(gray, is_dark=True)
    if len(faces) > 0:
        (x, y, w, h) = max(faces, key=lambda f: f[2] * f[3])
        h_img, w_img = gray.shape[:2]
        x1 = max(0, x); y1 = max(0, y)
        x2 = min(w_img, x + w); y2 = min(h_img, y + h)
        face_to_save = gray[y1:y2, x1:x2]
        pass
    else:
        return jsonify(success=False, message="A clear face is required."), 400
        pass
    resolved_id = owner_id_raw
    safe_phone  = "".join(c for c in phone if c.isdigit() or c == "+")
    if not resolved_id or resolved_id in ("-1", "0", ""):
        if safe_phone:
            conn2 = None
            try:
                conn2 = _db(); cur2 = conn2.cursor()
                cur2.execute("SELECT owner_id FROM owner_details WHERE phone = %s", (safe_phone,))
                r = cur2.fetchone()
                resolved_id = str(r[0]) if r else "0"
            except Exception as e:
                pass
            finally:
                if conn2:
                    try: conn2.close()
                    except Exception: pass
    if not re.fullmatch(r"[1-9][0-9]{0,8}", resolved_id):
        return jsonify(success=False, message="Registered owner ID required."), 400
    folder = os.path.join(SAMPLES_DIR, resolved_id)
    os.makedirs(folder, exist_ok=True)
    fn        = f"user.{resolved_id}.{count}.jpg"
    save_path = os.path.join(folder, fn)
    if not cv.imwrite(save_path, face_to_save):
        return jsonify({"success": False, "message": "Failed to write image"}), 500
    return jsonify({"success": True, "saved": fn, "count": count + 1})


@app.route("/api/train", methods=["POST"])
@require_auth
def api_train():
    faces, ids  = [], []
    trained_ids = set()
    new_label_map = {}
    def _scan(directory):
        for entry in os.scandir(directory):
            if entry.is_dir():
                _scan(entry.path)
            elif entry.name.lower().endswith(".jpg"):
                parts = entry.name.split(".")
                if len(parts) < 3: return
                try:    pid = int(parts[1])
                except: pid = abs(hash(parts[1])) % 100_000
                img = cv.imread(entry.path, cv.IMREAD_GRAYSCALE)
                if img is not None:
                    faces.append(normalize_face(img))
                    ids.append(pid); trained_ids.add(pid)
                    if pid not in new_label_map:
                        new_label_map[pid] = _get_owner_name(pid)
    _scan(SAMPLES_DIR)
    if not faces:
        return jsonify({"success": False,
                        "message": "No samples found — capture face samples first"}), 400
    clf = cv.face.LBPHFaceRecognizer_create()
    clf.train(faces, np.array(ids))
    clf.write(MODEL_PATH)
    with open(LABEL_MAP_PATH, "w") as f:
        json.dump({str(k): v for k, v in new_label_map.items()}, f, indent=2)
    pass
    if trained_ids:
        conn = None
        try:
            conn = _db(); cur = conn.cursor()
            ph = ",".join(["%s"] * len(trained_ids))
            cur.execute(
                f"UPDATE owner_details SET sample_status='Yes' WHERE owner_id IN ({ph})",
                tuple(trained_ids))
            conn.commit()
        except Exception as e: pass
        finally:
            if conn:
                try: conn.close()
                except Exception: pass
    _load_recognizer()
    return jsonify({"success": True,
                    "message": f"Trained {len(faces)} samples / {len(trained_ids)} owner(s)",
                    "owners": new_label_map})


@app.route("/api/owners")
@require_auth
def api_owners():
    conn = None
    try:
        conn = _db(); cur = conn.cursor()
        cur.execute("SELECT owner_id, name, phone, email, sample_status FROM owner_details")
        rows = cur.fetchall()
        return jsonify({"success": True, "owners": [
            {"id": r[0], "name": r[1], "phone": r[2],
             "email": r[3], "address": "", "status": r[4]}
            for r in rows]})
    except Exception as e:
        return jsonify({"success": False, "message": "Local service error"}), 500
    finally:
        if conn:
            try: conn.close()
            except Exception: pass


@app.route("/api/owners/<int:owner_id>", methods=["DELETE"])
@require_auth
def api_delete_owner(owner_id):
    conn = None
    try:
        conn = _db(); cur = conn.cursor()
        cur.execute("SELECT phone FROM owner_details WHERE owner_id = %s", (owner_id,))
        row = cur.fetchone()
        if not row:
            return jsonify({"success": False, "message": "Not found"}), 404
        safe = "".join(c for c in (row[0] or "") if c.isdigit() or c == "+")
        cur.execute("DELETE FROM owner_details WHERE owner_id = %s", (owner_id,))
        conn.commit()
        if owner_id:
            folder = os.path.join(SAMPLES_DIR, str(owner_id))
            if os.path.isdir(folder):
                import shutil; shutil.rmtree(folder)
        _invalidate_name_cache()
        for asset in (MODEL_PATH, LABEL_MAP_PATH):
            if os.path.isfile(asset):
                os.remove(asset)
        _load_recognizer()
        return jsonify({"success": True})
    except Exception as e:
        return jsonify({"success": False, "message": "Local service error"}), 500
    finally:
        if conn:
            try: conn.close()
            except Exception: pass



_build_blank_frame()
_load_recognizer()

if __name__ == "__main__":
    if not USERNAME or not PASSWORD:
        raise SystemExit("Set CAMERA_USER and CAMERA_PASSWORD in backend/.env")
    app.run(host="127.0.0.1", port=5000, debug=False, threaded=True)
