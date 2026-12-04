package com.example.hotspotwalkietalkie

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.ToneGenerator
import android.os.Build
import android.util.Base64
import org.json.JSONObject
import java.io.File
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.NetworkInterface
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec

class WalkieTalkieEngine(
    private val context: Context,
    private val onSpeakerState: (Boolean, String?) -> Unit,
    private val onPeersUpdate: (Int) -> Unit,
    private val onNewMessage: (ChatMessage) -> Unit
) {
    var callsign: String = Build.MODEL
    var currentGroup: String = "Public"
        private set
    private var groupPassword: String = ""
    val isGroupLocked: Boolean
        get() = groupPassword.isNotBlank()

    private val isRunning = AtomicBoolean(false)
    private val isTransmitting = AtomicBoolean(false)

    private val controlPort = 45454
    private val audioPort = 45455
    private val sampleRate = 16000

    private var controlSocket: DatagramSocket? = null
    private var audioSocket: DatagramSocket? = null

    private val activePeers = ConcurrentHashMap<String, Long>()
    private val scannedGroups = ConcurrentHashMap<String, GroupInfo>()
    private val imageChunks = ConcurrentHashMap<String, MutableMap<Int, ByteArray>>()

    fun setGroup(name: String, password: String) {
        currentGroup = name.trim().ifEmpty { "Public" }
        groupPassword = password
        activePeers.clear()
        onPeersUpdate(0)
    }

    fun getScannedGroups(): List<GroupInfo> {
        return scannedGroups.values.toList()
    }

    fun start() {
        if (isRunning.getAndSet(true)) return
        try {
            controlSocket = DatagramSocket(controlPort).apply { broadcast = true }
            audioSocket = DatagramSocket(audioPort).apply { broadcast = true }
        } catch (e: Exception) {
            e.printStackTrace()
            isRunning.set(false)
            return
        }

        Thread { listenControlPackets() }.start()
        Thread { listenAudioPackets() }.start()
        Thread { discoveryHeartbeatLoop() }.start()
    }

    fun stop() {
        isRunning.set(false)
        isTransmitting.set(false)
        try { controlSocket?.close() } catch (_: Exception) {}
        try { audioSocket?.close() } catch (_: Exception) {}
    }

    @SuppressLint("MissingPermission")
    fun startTransmitting() {
        if (!isRunning.get() || isTransmitting.getAndSet(true)) return
        Thread {
            val minBuf = AudioRecord.getMinBufferSize(
                sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(2048)

            var recorder: AudioRecord? = null
            try {
                recorder = AudioRecord(
                    MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                    sampleRate,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    minBuf
                )
                recorder.startRecording()
                val buf = ByteArray(1024)
                val broadcastAddr = InetAddress.getByName("255.255.255.255")

                while (isRunning.get() && isTransmitting.get()) {
                    val read = recorder.read(buf, 0, buf.size)
                    if (read > 0) {
                        val raw = buf.copyOf(read)
                        val payload = encryptIfNeeded(raw)
                        val header = "$currentGroup|$callsign|".toByteArray(Charsets.UTF_8)
                        val packetBytes = ByteBuffer.allocate(4 + header.size + payload.size)
                            .putInt(header.size)
                            .put(header)
                            .put(payload)
                            .array()
                        val pkt = DatagramPacket(packetBytes, packetBytes.size, broadcastAddr, audioPort)
                        audioSocket?.send(pkt)
                    }
                }
            } catch (e: Exception) {
                e.printStackTrace()
            } finally {
                try {
                    recorder?.stop()
                    recorder?.release()
                } catch (_: Exception) {}
            }
        }.start()
    }

    fun stopTransmitting(playBeep: Boolean = true) {
        if (isTransmitting.getAndSet(false) && playBeep) {
            try {
                ToneGenerator(AudioManager.STREAM_MUSIC, 70).startTone(ToneGenerator.TONE_PROP_BEEP, 120)
            } catch (_: Exception) {}
        }
    }

    fun sendTextToPeers(text: String) {
        val localMsg = ChatMessage(sender = "$callsign (You)", text = text)
        onNewMessage(localMsg)

        Thread {
            try {
                val encryptedText = Base64.encodeToString(
                    encryptIfNeeded(text.toByteArray(Charsets.UTF_8)),
                    Base64.NO_WRAP
                )
                val json = JSONObject().apply {
                    put("type", "TEXT")
                    put("group", currentGroup)
                    put("locked", isGroupLocked)
                    put("sender", callsign)
                    put("data", encryptedText)
                }.toString().toByteArray(Charsets.UTF_8)

                val pkt = DatagramPacket(json, json.size, InetAddress.getByName("255.255.255.255"), controlPort)
                controlSocket?.send(pkt)
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }.start()
    }

    fun sendImageToPeers(imageBytes: ByteArray, localPreviewPath: String) {
        onNewMessage(ChatMessage(sender = "$callsign (You)", imagePath = localPreviewPath))

        Thread {
            try {
                val encrypted = encryptIfNeeded(imageBytes)
                val msgId = "${System.currentTimeMillis()}"
                val chunkSize = 8192
                val totalChunks = (encrypted.size + chunkSize - 1) / chunkSize
                val addr = InetAddress.getByName("255.255.255.255")

                for (i in 0 until totalChunks) {
                    val start = i * chunkSize
                    val end = minOf(start + chunkSize, encrypted.size)
                    val slice = encrypted.copyOfRange(start, end)
                    val json = JSONObject().apply {
                        put("type", "IMG_CHUNK")
                        put("group", currentGroup)
                        put("locked", isGroupLocked)
                        put("sender", callsign)
                        put("id", msgId)
                        put("idx", i)
                        put("total", totalChunks)
                        put("data", Base64.encodeToString(slice, Base64.NO_WRAP))
                    }.toString().toByteArray(Charsets.UTF_8)

                    controlSocket?.send(DatagramPacket(json, json.size, addr, controlPort))
                    Thread.sleep(12)
                }
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }.start()
    }

    private fun discoveryHeartbeatLoop() {
        val addr = InetAddress.getByName("255.255.255.255")
        while (isRunning.get()) {
            try {
                val json = JSONObject().apply {
                    put("type", "HELLO")
                    put("group", currentGroup)
                    put("locked", isGroupLocked)
                    put("sender", callsign)
                }.toString().toByteArray(Charsets.UTF_8)
                controlSocket?.send(DatagramPacket(json, json.size, addr, controlPort))

                val now = System.currentTimeMillis()
                activePeers.entries.removeIf { now - it.value > 7000 }
                onPeersUpdate(activePeers.size)
                Thread.sleep(2500)
            } catch (_: Exception) {}
        }
    }

    private fun listenControlPackets() {
        val localIps = getLocalIpAddresses()
        val buf = ByteArray(32768)
        while (isRunning.get()) {
            try {
                val pkt = DatagramPacket(buf, buf.size)
                controlSocket?.receive(pkt)
                val senderIp = pkt.address?.hostAddress ?: continue
                if (senderIp in localIps) continue

                val rawStr = String(pkt.data, 0, pkt.length, Charsets.UTF_8)
                val json = JSONObject(rawStr)
                val type = json.optString("type")
                val group = json.optString("group", "Public")
                val locked = json.optBoolean("locked", false)
                val sender = json.optString("sender", senderIp)

                val gInfo = scannedGroups.getOrPut(group) { GroupInfo(group, locked) }
                gInfo.peerIps.add(senderIp)

                if (group != currentGroup || locked != isGroupLocked) continue
                activePeers[senderIp] = System.currentTimeMillis()
                onPeersUpdate(activePeers.size)

                when (type) {
                    "TEXT" -> {
                        val encBytes = Base64.decode(json.getString("data"), Base64.NO_WRAP)
                        val decBytes = decryptIfNeeded(encBytes) ?: continue
                        val msgText = String(decBytes, Charsets.UTF_8)
                        onNewMessage(ChatMessage(sender = sender, text = msgText))
                    }
                    "IMG_CHUNK" -> {
                        val id = json.getString("id")
                        val idx = json.getInt("idx")
                        val total = json.getInt("total")
                        val chunk = Base64.decode(json.getString("data"), Base64.NO_WRAP)
                        val map = imageChunks.getOrPut(id) { ConcurrentHashMap() }
                        map[idx] = chunk
                        if (map.size == total) {
                            imageChunks.remove(id)
                            val fullEnc = ByteArray(map.values.sumOf { it.size })
                            var pos = 0
                            for (i in 0 until total) {
                                val part = map[i] ?: continue
                                System.arraycopy(part, 0, fullEnc, pos, part.size)
                                pos += part.size
                            }
                            val decImg = decryptIfNeeded(fullEnc) ?: continue
                            val imgFile = File(context.cacheDir, "recv_${System.currentTimeMillis()}.jpg")
                            imgFile.writeBytes(decImg)
                            onNewMessage(ChatMessage(sender = sender, imagePath = imgFile.absolutePath))
                        }
                    }
                }
            } catch (_: Exception) {}
        }
    }

    private fun listenAudioPackets() {
        val localIps = getLocalIpAddresses()
        val minBuf = AudioTrack.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(2048)

        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(sampleRate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
            )
            .setBufferSizeInBytes(minBuf)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()

        track.play()
        val buf = ByteArray(8192)
        var lastSpeakTime = 0L

        while (isRunning.get()) {
            try {
                val pkt = DatagramPacket(buf, buf.size)
                audioSocket?.receive(pkt)
                val senderIp = pkt.address?.hostAddress ?: continue
                if (senderIp in localIps || pkt.length < 6) continue

                val bb = ByteBuffer.wrap(pkt.data, 0, pkt.length)
                val headerLen = bb.int
                if (headerLen <= 0 || headerLen > pkt.length - 4) continue

                val headerBytes = ByteArray(headerLen)
                bb.get(headerBytes)
                val parts = String(headerBytes, Charsets.UTF_8).split("|")
                if (parts.size < 2 || parts[0] != currentGroup) continue

                val encAudio = ByteArray(bb.remaining())
                bb.get(encAudio)
                val pcm = decryptIfNeeded(encAudio) ?: continue

                track.write(pcm, 0, pcm.size)
                lastSpeakTime = System.currentTimeMillis()
                onSpeakerState(true, parts[1])
            } catch (_: Exception) {
                if (lastSpeakTime > 0 && System.currentTimeMillis() - lastSpeakTime > 600) {
                    lastSpeakTime = 0L
                    onSpeakerState(false, null)
                }
            }
        }
        try {
            track.stop()
            track.release()
        } catch (_: Exception) {}
    }

    private fun deriveKey(): SecretKeySpec {
        val digest = MessageDigest.getInstance("SHA-256")
        val keyBytes = digest.digest("$currentGroup:$groupPassword".toByteArray(Charsets.UTF_8))
        return SecretKeySpec(keyBytes, "AES")
    }

    private fun encryptIfNeeded(data: ByteArray): ByteArray {
        if (groupPassword.isBlank()) return data
        val cipher = Cipher.getInstance("AES/ECB/PKCS5Padding")
        cipher.init(Cipher.ENCRYPT_MODE, deriveKey())
        return cipher.doFinal(data)
    }

    private fun decryptIfNeeded(data: ByteArray): ByteArray? {
        if (groupPassword.isBlank()) return data
        return try {
            val cipher = Cipher.getInstance("AES/ECB/PKCS5Padding")
            cipher.init(Cipher.DECRYPT_MODE, deriveKey())
            cipher.doFinal(data)
        } catch (_: Exception) {
            null
        }
    }

    private fun getLocalIpAddresses(): Set<String> {
        val result = mutableSetOf<String>()
        try {
            val interfaces = NetworkInterface.getNetworkInterfaces()
            while (interfaces.hasMoreElements()) {
                val addresses = interfaces.nextElement().inetAddresses
                while (addresses.hasMoreElements()) {
                    addresses.nextElement().hostAddress?.let { result.add(it) }
                }
            }
        } catch (_: Exception) {}
        return result
    }
}
