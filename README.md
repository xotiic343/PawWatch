# 🐾 PawWatch — Live Dog Monitor

A real-time dog monitoring system using WebRTC. Stream from an Android tablet and watch from any browser.

```
[Android Tablet] ──WebRTC──► [Signaling Backend (Render)] ◄──WebRTC── [Browser (Vercel)]
```

---

## Files

| File | Purpose |
|---|---|
| `main.py` | FastAPI WebSocket signaling server |
| `requirements.txt` | Python dependencies |
| `render.yaml` | Render deployment config |
| `index.html` | Browser viewer (single file, Vercel-ready) |
| `MainActivity.kt` | Android tablet streamer |
| `AndroidManifest.xml` | Android permissions |
| `build.gradle` | Android Gradle dependencies |

---

## Environment Variables

### Backend (Render)
| Variable | Description | Required |
|---|---|---|
| `PAWWATCH_API_KEY` | Secret key for tablet auth | ✅ Yes |
| `ALLOWED_ORIGIN` | Your Vercel frontend URL | Recommended |
| `TURN_URL` | TURN server URL (e.g. `turn:your-turn.com:3478`) | Optional |
| `TURN_USERNAME` | TURN server username | Optional |
| `TURN_CREDENTIAL` | TURN server credential | Optional |

### Android (`local.properties` or CI)
| Variable | Description |
|---|---|
| `PAWWATCH_API_KEY` | Same value as backend API key |

---

## Deploy: Backend → Render

1. Push all backend files (`main.py`, `requirements.txt`, `render.yaml`) to a GitHub repo.
2. Go to [render.com](https://render.com) → **New Web Service** → connect your repo.
3. Render will auto-detect `render.yaml`. Click **Apply**.
4. In the Render dashboard, copy the auto-generated `PAWWATCH_API_KEY` value from the Environment tab.
5. Your backend URL will be: `https://pawwatch-signaling.onrender.com`

> **Note**: Free Render instances spin down after 15 min of inactivity. The first connection may take ~30 seconds to wake up.

---

## Deploy: Frontend → Vercel

1. Create a new Vercel project and drag-and-drop `index.html` — or link a GitHub repo containing it.
2. Before deploying, open `index.html` and set your backend URL on this line:
   ```js
   const BACKEND_URL = ... + (window.PAWWATCH_BACKEND || 'your-backend.onrender.com');
   ```
   Replace `your-backend.onrender.com` with your actual Render URL (without `https://`).
3. Deploy. Vercel will give you a URL like `https://pawwatch.vercel.app`.
4. Go back to Render → Environment → set `ALLOWED_ORIGIN` to your Vercel URL.

---

## Build: Android APK

### Prerequisites
- Android Studio (Hedgehog or newer)
- Android SDK 26+
- A physical Android tablet with a camera

### Steps

1. Create a new Android project in Android Studio:
   - Template: **Empty Views Activity**
   - Package: `com.pawwatch.android`
   - Language: **Kotlin**
   - Min SDK: **API 26**

2. Replace generated files:
   - `app/src/main/java/com/pawwatch/android/MainActivity.kt` ← your `MainActivity.kt`
   - `app/src/main/AndroidManifest.xml` ← your `AndroidManifest.xml`
   - `app/build.gradle` ← your `build.gradle`

3. Add your backend URL and API key:
   - Open `MainActivity.kt` and update:
     ```kotlin
     private const val BACKEND_WS = "wss://your-backend.onrender.com"
     ```
   - In `local.properties`, add:
     ```
     PAWWATCH_API_KEY=your-api-key-from-render
     ```

4. Create a basic layout `app/src/main/res/layout/activity_main.xml`:
   ```xml
   <?xml version="1.0" encoding="utf-8"?>
   <LinearLayout xmlns:android="http://schemas.android.com/apk/res/android"
       android:layout_width="match_parent"
       android:layout_height="match_parent"
       android:orientation="vertical"
       android:background="#080B12"
       android:padding="24dp">

       <org.webrtc.SurfaceViewRenderer
           android:id="@+id/surfaceView"
           android:layout_width="match_parent"
           android:layout_height="0dp"
           android:layout_weight="1"/>

       <EditText android:id="@+id/roomInput"
           android:layout_width="match_parent" android:layout_height="wrap_content"
           android:hint="Room ID (6 chars)" android:textColorHint="#888"
           android:textColor="#fff" android:inputType="textCapCharacters"/>

       <EditText android:id="@+id/passwordInput"
           android:layout_width="match_parent" android:layout_height="wrap_content"
           android:hint="Password (optional)" android:textColorHint="#888"
           android:textColor="#fff" android:inputType="textPassword"/>

       <LinearLayout android:layout_width="match_parent" android:layout_height="wrap_content"
           android:orientation="horizontal" android:layout_marginTop="8dp">
           <Button android:id="@+id/generateBtn"
               android:layout_width="wrap_content" android:layout_height="wrap_content"
               android:text="Generate ID"/>
           <Button android:id="@+id/connectBtn"
               android:layout_width="0dp" android:layout_height="wrap_content"
               android:layout_weight="1" android:layout_marginStart="8dp"
               android:text="Start Streaming"
               android:backgroundTint="#00E5FF"/>
       </LinearLayout>

       <Switch android:id="@+id/wakeLockToggle"
           android:layout_width="wrap_content" android:layout_height="wrap_content"
           android:layout_marginTop="8dp"
           android:text="Keep screen on (battery saver off)"
           android:textColor="#aaa"/>

       <TextView android:id="@+id/statusText"
           android:layout_width="match_parent" android:layout_height="wrap_content"
           android:layout_marginTop="12dp"
           android:text="Ready" android:textColor="#00E5FF"/>

       <TextView android:id="@+id/roomIdDisplay"
           android:layout_width="match_parent" android:layout_height="wrap_content"
           android:textColor="#BF00FF" android:textSize="22sp"
           android:fontFamily="monospace" android:letterSpacing="0.3"/>
   </LinearLayout>
   ```

5. **Build APK**:
   - `Build → Generate Signed Bundle / APK → APK`
   - Or for quick sideloading: `Build → Build Bundle(s)/APK(s) → Build APK(s)`

6. **Sideload to tablet**:
   - Enable Developer Options on tablet → USB Debugging
   - Connect via USB and run: `adb install app/build/outputs/apk/debug/app-debug.apk`
   - Or transfer the APK file and open it on the tablet directly

---

## How It Works

1. **Tablet** opens the app, enters (or generates) a 6-character room ID, taps **Start Streaming**.
2. The tablet connects to the backend via WebSocket and waits.
3. **Browser** opens `index.html`, enters the same room ID, clicks **Connect**.
4. The backend relays the WebRTC **offer** from the tablet to the browser.
5. The browser sends back an **answer** via the backend.
6. ICE candidates are exchanged through the backend.
7. A direct peer-to-peer WebRTC connection is established — video streams directly tablet→browser with minimal latency.

---

## Security Notes

- Room IDs are 6-character alphanumeric strings (~1 billion combinations).
- The tablet streamer authenticates with an API key (never exposed in the browser frontend).
- Optional per-room passwords add a second layer.
- All connections use WSS (WebSocket Secure) in production — HTTPS is enforced by Render and Vercel.
- Secrets are stored as environment variables — nothing is hardcoded.
- For production, add a TURN server for NAT traversal in restrictive networks (Twilio, Metered.ca, or self-hosted coturn).

---

## Tips

- **Low latency**: WebRTC is peer-to-peer once connected. Expect 100–400ms on a good network.
- **Firewall issues**: If the stream won't connect, you need a TURN server. Add `TURN_URL`, `TURN_USERNAME`, and `TURN_CREDENTIAL` to your Render environment and update `ICE_SERVERS` in the frontend.
- **Multiple viewers**: The current backend supports one streamer per room, multiple viewers (each gets their own peer connection negotiation).
- **Wake lock**: Enable the "keep screen on" toggle on the tablet to prevent the camera stream from stopping.
