package com.pawwatch.android

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.PowerManager
import android.view.WindowManager
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import org.json.JSONObject
import org.webrtc.*
import okhttp3.*
import java.security.SecureRandom

class MainActivity : AppCompatActivity() {

    // ── Views ──────────────────────────────────────────────
    private lateinit var surfaceView: SurfaceViewRenderer
    private lateinit var statusText: TextView
    private lateinit var roomIdText: TextView
    private lateinit var connectBtn: Button
    private lateinit var generateBtn: Button
    private lateinit var roomInput: EditText
    private lateinit var passwordInput: EditText
    private lateinit var wakeLockToggle: Switch

    // ── WebRTC ─────────────────────────────────────────────
    private var peerConnectionFactory: PeerConnectionFactory? = null
    private var peerConnection: PeerConnection? = null
    private var localStream: MediaStream? = null
    private var videoCapturer: CameraVideoCapturer? = null
    private var videoSource: VideoSource? = null
    private var audioSource: AudioSource? = null
    private var eglBase: EglBase = EglBase.create()

    // ── Networking ─────────────────────────────────────────
    private var webSocket: WebSocket? = null
    private val client = OkHttpClient()
    private var isStreaming = false
    private var wakeLock: PowerManager.WakeLock? = null

    // ── Config ─────────────────────────────────────────────
    companion object {
        private const val CAMERA_PERMISSION_REQUEST = 100
        // Replace with your Render backend URL
        private const val BACKEND_WS = "wss://your-backend.onrender.com"
        private const val API_KEY    = BuildConfig.PAWWATCH_API_KEY
        private val CHARS = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
        private val rng = SecureRandom()
    }

    // ──────────────────────────────────────────────────────
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(R.layout.activity_main)

        bindViews()
        setupWakeLock()
        requestCameraPermission()

        generateBtn.setOnClickListener { roomInput.setText(randomRoomId()) }
        connectBtn.setOnClickListener {
            if (isStreaming) stopStreaming() else startStreaming()
        }
    }

    private fun bindViews() {
        surfaceView   = findViewById(R.id.surfaceView)
        statusText    = findViewById(R.id.statusText)
        roomIdText    = findViewById(R.id.roomIdDisplay)
        connectBtn    = findViewById(R.id.connectBtn)
        generateBtn   = findViewById(R.id.generateBtn)
        roomInput     = findViewById(R.id.roomInput)
        passwordInput = findViewById(R.id.passwordInput)
        wakeLockToggle= findViewById(R.id.wakeLockToggle)
    }

    private fun setupWakeLock() {
        val pm = getSystemService(POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "PawWatch::StreamLock")
        wakeLockToggle.setOnCheckedChangeListener { _, checked ->
            if (checked) wakeLock?.acquire(10 * 60 * 60 * 1000L) else wakeLock?.release()
        }
    }

    // ── Permissions ────────────────────────────────────────
    private fun requestCameraPermission() {
        val perms = arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)
        val missing = perms.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isNotEmpty()) {
            ActivityCompat.requestPermissions(this, missing.toTypedArray(), CAMERA_PERMISSION_REQUEST)
        } else {
            initWebRTC()
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == CAMERA_PERMISSION_REQUEST && grantResults.all { it == PackageManager.PERMISSION_GRANTED }) {
            initWebRTC()
        } else {
            setStatus("❌ Camera permission required")
        }
    }

    // ── WebRTC Init ────────────────────────────────────────
    private fun initWebRTC() {
        PeerConnectionFactory.initialize(
            PeerConnectionFactory.InitializationOptions.builder(applicationContext)
                .setEnableInternalTracer(true)
                .createInitializationOptions()
        )

        val options = PeerConnectionFactory.Options()
        val encoderFactory = DefaultVideoEncoderFactory(eglBase.eglBaseContext, true, true)
        val decoderFactory = DefaultVideoDecoderFactory(eglBase.eglBaseContext)

        peerConnectionFactory = PeerConnectionFactory.builder()
            .setOptions(options)
            .setVideoEncoderFactory(encoderFactory)
            .setVideoDecoderFactory(decoderFactory)
            .createPeerConnectionFactory()

        surfaceView.init(eglBase.eglBaseContext, null)
        surfaceView.setMirror(true)
        surfaceView.setEnableHardwareScaler(true)

        setStatus("Ready — enter a room ID and tap Start")
    }

    private fun createLocalStream() {
        val factory = peerConnectionFactory ?: return

        // Camera capturer
        val enumerator = Camera2Enumerator(this)
        val deviceName = enumerator.deviceNames.firstOrNull { enumerator.isBackFacing(it) }
            ?: enumerator.deviceNames.firstOrNull()
            ?: return

        videoCapturer = enumerator.createCapturer(deviceName, null)
        videoSource   = factory.createVideoSource(videoCapturer!!.isScreencast)
        videoCapturer!!.initialize(
            SurfaceTextureHelper.create("CaptureThread", eglBase.eglBaseContext),
            applicationContext,
            videoSource!!.capturerObserver
        )
        videoCapturer!!.startCapture(1280, 720, 30)

        val videoTrack = factory.createVideoTrack("pawwatch_video", videoSource)
        videoTrack.addSink(surfaceView)

        audioSource = factory.createAudioSource(MediaConstraints())
        val audioTrack = factory.createAudioTrack("pawwatch_audio", audioSource)

        localStream = factory.createLocalMediaStream("pawwatch_stream")
        localStream!!.addTrack(videoTrack)
        localStream!!.addTrack(audioTrack)
    }

    // ── Streaming ──────────────────────────────────────────
    private fun startStreaming() {
        val roomId  = roomInput.text.toString().trim().uppercase()
        val password = passwordInput.text.toString().trim()

        if (roomId.length != 6) {
            setStatus("⚠ Room ID must be 6 characters"); return
        }

        createLocalStream()
        connectSignaling(roomId, password)
        isStreaming = true
        connectBtn.text = "Stop Streaming"
        roomIdText.text = roomId
        setStatus("Connecting…")
    }

    private fun stopStreaming() {
        webSocket?.close(1000, "User stopped"); webSocket = null
        videoCapturer?.stopCapture(); videoCapturer?.dispose(); videoCapturer = null
        videoSource?.dispose(); videoSource = null
        audioSource?.dispose(); audioSource = null
        localStream?.dispose(); localStream = null
        peerConnection?.close(); peerConnection = null
        isStreaming = false
        connectBtn.text = "Start Streaming"
        setStatus("Stopped")
    }

    // ── Signaling WebSocket ────────────────────────────────
    private fun connectSignaling(roomId: String, password: String) {
        val url = "$BACKEND_WS/ws/streamer/$roomId" +
            "?api_key=${API_KEY}" +
            (if (password.isNotBlank()) "&password=${password}" else "")

        val request = Request.Builder().url(url).build()
        webSocket = client.newWebSocket(request, object : WebSocketListener() {

            override fun onOpen(ws: WebSocket, response: Response) {
                runOnUiThread { setStatus("✅ Connected — waiting for viewers") }
            }

            override fun onMessage(ws: WebSocket, text: String) {
                val msg = JSONObject(text)
                when (msg.getString("type")) {
                    "viewer-joined" -> {
                        runOnUiThread { setStatus("👁 Viewer joined — sending offer") }
                        createAndSendOffer()
                    }
                    "answer" -> {
                        val sdp = msg.getJSONObject("sdp")
                        val sessionDescription = SessionDescription(
                            SessionDescription.Type.ANSWER,
                            sdp.getString("sdp")
                        )
                        peerConnection?.setRemoteDescription(
                            SimpleSdpObserver("setRemoteDesc"), sessionDescription
                        )
                        runOnUiThread { setStatus("🔴 Live") }
                    }
                    "ice-candidate" -> {
                        val cand = msg.getJSONObject("candidate")
                        val candidate = IceCandidate(
                            cand.getString("sdpMid"),
                            cand.getInt("sdpMLineIndex"),
                            cand.getString("candidate")
                        )
                        peerConnection?.addIceCandidate(candidate)
                    }
                }
            }

            override fun onFailure(ws: WebSocket, t: Throwable, response: Response?) {
                runOnUiThread { setStatus("❌ Connection failed: ${t.message}") }
            }

            override fun onClosed(ws: WebSocket, code: Int, reason: String) {
                runOnUiThread { setStatus("Disconnected: $reason") }
            }
        })
    }

    private fun createAndSendOffer() {
        val factory = peerConnectionFactory ?: return

        val iceServers = listOf(
            PeerConnection.IceServer.builder("stun:stun.l.google.com:19302").createIceServer(),
            PeerConnection.IceServer.builder("stun:stun1.l.google.com:19302").createIceServer()
        )

        val config = PeerConnection.RTCConfiguration(iceServers).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
        }

        peerConnection = factory.createPeerConnection(config, object : PeerConnection.Observer {
            override fun onSignalingChange(state: PeerConnection.SignalingState?) {}
            override fun onIceConnectionChange(state: PeerConnection.IceConnectionState?) {
                runOnUiThread {
                    if (state == PeerConnection.IceConnectionState.CONNECTED) setStatus("🔴 Live")
                    if (state == PeerConnection.IceConnectionState.DISCONNECTED) setStatus("⚠ Viewer disconnected")
                }
            }
            override fun onIceConnectionReceivingChange(b: Boolean) {}
            override fun onIceGatheringChange(state: PeerConnection.IceGatheringState?) {}
            override fun onIceCandidate(candidate: IceCandidate?) {
                candidate ?: return
                val msg = JSONObject()
                    .put("type", "ice-candidate")
                    .put("candidate", JSONObject()
                        .put("sdpMid", candidate.sdpMid)
                        .put("sdpMLineIndex", candidate.sdpMLineIndex)
                        .put("candidate", candidate.sdp))
                webSocket?.send(msg.toString())
            }
            override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>?) {}
            override fun onAddStream(stream: MediaStream?) {}
            override fun onRemoveStream(stream: MediaStream?) {}
            override fun onDataChannel(dc: DataChannel?) {}
            override fun onRenegotiationNeeded() {}
            override fun onAddTrack(receiver: RtpReceiver?, streams: Array<out MediaStream>?) {}
        })

        localStream?.let { stream ->
            stream.videoTracks.forEach { peerConnection?.addTrack(it) }
            stream.audioTracks.forEach { peerConnection?.addTrack(it) }
        }

        val constraints = MediaConstraints().apply {
            mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveAudio", "false"))
            mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveVideo", "false"))
        }

        peerConnection?.createOffer(object : SimpleSdpObserver("createOffer") {
            override fun onCreateSuccess(desc: SessionDescription?) {
                desc ?: return
                peerConnection?.setLocalDescription(SimpleSdpObserver("setLocalDesc"), desc)
                val msg = JSONObject()
                    .put("type", "offer")
                    .put("sdp", JSONObject()
                        .put("type", desc.type.canonicalForm())
                        .put("sdp", desc.description))
                webSocket?.send(msg.toString())
            }
        }, constraints)
    }

    // ── Helpers ────────────────────────────────────────────
    private fun setStatus(msg: String) {
        statusText.text = msg
    }

    private fun randomRoomId(): String =
        (1..6).map { CHARS[rng.nextInt(CHARS.length)] }.joinToString("")

    override fun onDestroy() {
        super.onDestroy()
        stopStreaming()
        surfaceView.release()
        eglBase.release()
        peerConnectionFactory?.dispose()
        wakeLock?.let { if (it.isHeld) it.release() }
    }

    // ── SdpObserver wrapper ────────────────────────────────
    open inner class SimpleSdpObserver(private val tag: String) : SdpObserver {
        override fun onCreateSuccess(p0: SessionDescription?) {}
        override fun onSetSuccess() {}
        override fun onCreateFailure(p0: String?) { android.util.Log.e("SDP-$tag", "onCreateFailure: $p0") }
        override fun onSetFailure(p0: String?) { android.util.Log.e("SDP-$tag", "onSetFailure: $p0") }
    }
}
