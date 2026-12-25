import AVFoundation
import Accelerate

/// Independent cascades for the two channels. Delay memory survives successive chunks.
private final class EqualizerBank {
  let filter: vDSP_biquad_Setup?
  var delay: [Float]
  init(rate: Double, gains: [Double]) {
    var coefficients = [Double]()
    for (f, gain) in zip(StudioTone.hz, gains) where Double(f) < rate * 0.49 && abs(gain) > 0.01 {
      let a = pow(10, min(12, max(-12, gain)) / 40)
      let omega = 2 * Double.pi * Double(f) / rate
      let alpha = sin(omega) / (2 * 4.3)
      let cosine = cos(omega)
      let a0 = 1 + alpha / a
      coefficients += [
        (1 + alpha * a) / a0, -2 * cosine / a0, (1 - alpha * a) / a0, -2 * cosine / a0,
        (1 - alpha / a) / a0,
      ]
    }
    let count = coefficients.count / 5
    delay = Array(repeating: 0, count: 2 * count + 2)
    filter = count == 0 ? nil : vDSP_biquad_CreateSetup(coefficients, vDSP_Length(count))
  }
  deinit { if let filter { vDSP_biquad_DestroySetup(filter) } }
  func apply(_ x: UnsafeMutablePointer<Float>, _ n: Int) {
    if let filter { vDSP_biquad(filter, &delay, x, 1, x, 1, vDSP_Length(n)) }
  }
}
final class StudioDSP {
  private let left: EqualizerBank, right: EqualizerBank, tone: StudioTone
  private let attack: Float, release: Float
  private var envelope: Float = 0
  init(_ profile: StudioTone, rate: Double) {
    left = EqualizerBank(rate: rate, gains: profile.left)
    right = EqualizerBank(rate: rate, gains: profile.right)
    attack = Float(exp(-1 / (rate * 0.01)))
    release = Float(exp(-1 / (rate * 0.2)))
    tone = profile
  }
  func process(_ buffer: AVAudioPCMBuffer) {
    guard let data = buffer.floatChannelData, !buffer.format.isInterleaved else { return }
    let n = Int(buffer.frameLength)
    let stereo = buffer.format.channelCount == 2
    left.apply(data[0], n)
    if stereo { right.apply(data[1], n) }
    let width = Float(tone.mono ? 0 : tone.width * (1 - tone.feed))
    for i in 0..<n {
      let l = data[0][i]
      let r = stereo ? data[1][i] : l
      let mid = (l + r) * 0.5
      let side = (l - r) * 0.5 * width * (tone.swap ? -1 : 1)
      let x = tone.solo == 2 ? mid - side : mid + side
      let y = (tone.solo == 1 ? mid + side : mid - side) * (tone.phase ? -1 : 1)
      let peak = max(abs(x), abs(y))
      var gain: Float = 1
      if tone.compression {
        let k = peak > envelope ? attack : release
        envelope = k * envelope + (1 - k) * peak
        if envelope > 0.125 { gain = powf(envelope / 0.125, -2 / 3) }
      }
      if tone.protect && peak * gain > 0.95 { gain = 0.95 / peak }
      data[0][i] = x * gain
      if stereo { data[1][i] = y * gain }
    }
  }
}
extension StudioTone {
  var requiresDSP: Bool {
    solo > 0 || mono || swap || phase || compression || width != 1 || feed != 0
      || left.contains { $0 != 0 } || right.contains { $0 != 0 }
  }
}
