package app.frase.probe

import android.content.res.AssetManager
import com.k2fsa.sherpa.onnx.EndpointConfig
import com.k2fsa.sherpa.onnx.EndpointRule
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineRecognizer
import com.k2fsa.sherpa.onnx.OnlineRecognizerConfig
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Turns Spanish speech into text, entirely on the phone. Use from one thread only.
 * [onText] gets the sentence so far; `done` is true when the sentence has ended.
 */
class SpanishEngine(assets: AssetManager, private val onText: (text: String, done: Boolean) -> Unit) {

    private val recognizer = OnlineRecognizer(
        assets,
        OnlineRecognizerConfig(
            featConfig = FeatureConfig(sampleRate = RATE, featureDim = 80),
            modelConfig = OnlineModelConfig(
                transducer = OnlineTransducerModelConfig(
                    encoder = "es/encoder.onnx",
                    decoder = "es/decoder.onnx",
                    joiner = "es/joiner.onnx",
                ),
                tokens = "es/tokens.txt",
                numThreads = 2,
            ),
            endpointConfig = EndpointConfig(
                rule1 = EndpointRule(false, 2.4f, 0f),
                rule2 = EndpointRule(true, 0.8f, 0f),
                rule3 = EndpointRule(false, 0f, 20f),
            ),
            enableEndpoint = true,
        ),
    )
    private val stream = recognizer.createStream()
    private val gain = AutoGain()
    private var last = ""

    fun accept(samples: ShortArray) {
        stream.acceptWaveform(gain.apply(samples), RATE)
        while (recognizer.isReady(stream)) recognizer.decode(stream)
        val text = recognizer.getResult(stream).text.trim()
        val done = recognizer.isEndpoint(stream)
        if (text.isNotEmpty() && (done || text != last)) onText(text, done)
        last = text
        if (done) {
            recognizer.reset(stream)
            last = ""
        }
    }

    fun release() {
        stream.release()
        recognizer.release()
    }

    companion object {
        const val RATE = 16_000
    }
}

/** Boosts quiet videos to a level the speech model can hear. Never turns loud ones down. */
class AutoGain {
    private var level = 0.0

    fun apply(samples: ShortArray): FloatArray {
        var sum = 0.0
        for (s in samples) sum += (s / 32768.0) * (s / 32768.0)
        val rms = sqrt(sum / max(1, samples.size))
        // Follow louder sound at once, quieter sound slowly; ignore silence.
        if (rms > SILENCE) level = if (rms > level) rms else level * 0.98 + rms * 0.02
        val gain = if (level > 0) min(MAX_GAIN, max(1.0, TARGET / level)) else 1.0
        return FloatArray(samples.size) { (samples[it] / 32768.0 * gain).coerceIn(-1.0, 1.0).toFloat() }
    }

    private companion object {
        const val SILENCE = 0.0003
        const val TARGET = 0.08
        const val MAX_GAIN = 40.0
    }
}
