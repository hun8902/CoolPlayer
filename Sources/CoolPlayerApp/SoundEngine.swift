import AVFoundation
import Combine
import CoreAudio
import Foundation

/// Observe output changes without running a polling timer when playback is idle.
final class OutputObserver {
    private var address = AudioObjectPropertyAddress(
        mSelector: kAudioHardwarePropertyDefaultOutputDevice, mScope: kAudioObjectPropertyScopeGlobal,
        mElement: kAudioObjectPropertyElementMain)
    private let listener: AudioObjectPropertyListenerBlock
    init(_ action: @escaping @MainActor () -> Void) {
        listener = { _, _ in Task { @MainActor in action() } }
        AudioObjectAddPropertyListenerBlock(AudioObjectID(kAudioObjectSystemObject), &address, .main, listener)
    }
    deinit {
        AudioObjectRemovePropertyListenerBlock(AudioObjectID(kAudioObjectSystemObject), &address, .main, listener)
    }
}

/// A short frequency sample for each display band. Never writes into the playback buffer.
final class BandMeter: ObservableObject, @unchecked Sendable {
    @Published var levels = Array(repeating: 0.0, count: 10)
    private let frequencies = Equalizer().frequencies
    func measure(_ buffer: UnsafePointer<AudioBufferList>, rate: Double, frames: Int) {
        let first = buffer.pointee.mBuffers
        guard let raw = first.mData, frames > 0, rate > 0 else { return }
        let samples = raw.assumingMemoryBound(to: Float.self)
        let stride = max(1, Int(first.mNumberChannels))
        let n = min(4096, frames, Int(first.mDataByteSize) / 4 / stride)
        guard n > 0 else { return }
        let values = frequencies.map { hz -> Double in
            if hz >= rate * 0.49 { return 0 }
            let coeff = 2 * cos(2 * Double.pi * hz / rate)
            var prev = 0.0
            var older = 0.0
            for i in 0..<n {
                let sample = Double(samples[i * stride]) + coeff * prev - older
                older = prev
                prev = sample
            }
            let power = max(0, prev * prev + older * older - coeff * prev * older)
            let db = 20 * log10(max(1e-8, 2 * sqrt(power) / Double(n)))
            return min(1, max(0, (db + 72) / 72))
        }
        DispatchQueue.main.async { [weak self] in self?.levels = values }
    }
}

struct OutputDevice: Equatable {
    var id: String
    var name: String
    static var current: OutputDevice {
        var address = AudioObjectPropertyAddress(
            mSelector: kAudioHardwarePropertyDefaultOutputDevice, mScope: kAudioObjectPropertyScopeGlobal,
            mElement: kAudioObjectPropertyElementMain)
        var device = AudioDeviceID(0)
        var size = UInt32(MemoryLayout<AudioDeviceID>.size)
        let unknown = OutputDevice(id: "", name: "기본 출력")
        guard
            AudioObjectGetPropertyData(AudioObjectID(kAudioObjectSystemObject), &address, 0, nil, &size, &device)
                == noErr, device != 0
        else { return unknown }
        func string(_ key: AudioObjectPropertySelector) -> String? {
            address.mSelector = key
            var field: Unmanaged<CFString>?
            var bytes = UInt32(MemoryLayout.size(ofValue: field))
            guard AudioObjectGetPropertyData(device, &address, 0, nil, &bytes, &field) == noErr else { return nil }
            return field?.takeRetainedValue() as String?
        }
        return OutputDevice(
            id: string(kAudioDevicePropertyDeviceUID) ?? "", name: string(kAudioObjectPropertyName) ?? unknown.name)
    }
}
struct Equalizer: Codable, Equatable {
    var frequencies: [Double] = [31, 63, 125, 250, 500, 1000, 2000, 4000, 8000, 16000]
    var gain = Array(repeating: 0.0, count: 10)
    var q = Array(repeating: 1.4, count: 10)
    var preamp = 0.0
    var balance = 0.0
    var valid: Bool { [frequencies, gain, q].allSatisfy { $0.count == 10 } }
    static var bass: Self {
        var p = Self()
        p.gain = [5, 4, 3, 1, 0, 0, 0, 0, 1, 1]
        p.preamp = -5
        return p
    }
    static var vocal: Self {
        var p = Self()
        p.gain = [-3, -2, -1, 0, 2, 3, 4, 2, 1, 0]
        p.preamp = -4
        return p
    }
}
struct SoundOptions: Codable {
    var enabled = false, normalize = false, album = false, protect = true, skip = false
    var target = -14.0
    var shared = Equalizer()
    var devices: [String: Equalizer] = [:]
    var presets: [String: Equalizer] = [:]
    var cars: Set<String> = []
    func profile(_ device: OutputDevice) -> Equalizer {
        let p = devices[device.id] ?? shared
        return p.valid ? p : Equalizer()
    }
}

/// The audio clock owns both chapter boundaries and video synchronization.
@MainActor final class SoundEngine {
    let engine = AVAudioEngine()
    let source = AVAudioPlayerNode()
    let eq = AVAudioUnitEQ(numberOfBands: 10)
    let file: AVAudioFile
    let item: Track
    let duration: Double
    private var generation = 0
    private var anchor = 0.0
    private var playing = false
    private var configuration: AnyCancellable?
    private var movieFailure: NSKeyValueObservation?
    var movie: AVPlayer?
    var onFinish: (() -> Void)?
    var onRoute: (() -> Void)?
    var onError: ((String) -> Void)?
    var end: Double?
    var volume: Float {
        get { engine.mainMixerNode.outputVolume }
        set { engine.mainMixerNode.outputVolume = min(1, max(0, newValue)) }
    }
    var currentTime: Double {
        guard playing, let time = source.lastRenderTime, let rendered = source.playerTime(forNodeTime: time),
            rendered.sampleRate > 0
        else { return anchor }
        return min(duration, anchor + max(0, Double(rendered.sampleTime) / rendered.sampleRate))
    }
    private var studioTone:StudioTone?
    private var dsp:StudioDSP?
    private var queuedUntil:Int64=0
    var tempo: AVAudioUnitTimePitch?
    init(_ track: Track, volume: Double, tone:StudioTone?=nil,practice:Bool=false) throws {
        item = track
        let file = try AVAudioFile(forReading: track.url)
        self.file = file
        let format = file.processingFormat
        let total = Double(file.length) / format.sampleRate - track.begin
        duration = track.isClip ? min(total, track.duration) : total
        guard duration.isFinite, duration > 0, format.channelCount > 0 else {
            throw ToolFailure(message: "재생 가능한 오디오 구간이 없습니다.")
        }
        if let tone,tone.requiresDSP,format.channelCount<=2 {studioTone=tone}
        engine.attach(source)
        engine.attach(eq)
        var last: AVAudioNode = eq
        if practice || (tone?.rate ?? 1) != 1 || (tone?.pitch ?? 0) != 0 {
            let tone=tone ?? StudioTone()
            let unit = AVAudioUnitTimePitch()
            unit.rate = Float(tone.rate);unit.pitch = Float(tone.pitch*100)
            tempo=unit;engine.attach(unit)
            #if compiler(>=6.4)
            if #available(macOS 27,*) {try engine.connectNode(eq,to:unit,format:format)}
            else {engine.connect(eq,to:unit,format:format)}
            #else
            engine.connect(eq,to:unit,format:format)
            #endif
            last=unit
        }
        #if compiler(>=6.4)
            if #available(macOS 27, *) {
                try engine.connectNode(source, to: eq, format: format)
                try engine.connectNode(last, to: engine.mainMixerNode, format: format)
            } else {
                engine.connect(source, to: eq, format: format)
                engine.connect(last, to: engine.mainMixerNode, format: format)
            }
        #else
            engine.connect(source, to: eq, format: format)
            engine.connect(last, to: engine.mainMixerNode, format: format)
        #endif
        self.volume = Float(volume)
        configuration = NotificationCenter.default.publisher(for: .AVAudioEngineConfigurationChange, object: engine)
            .receive(on: DispatchQueue.main).sink { [weak self] _ in self?.onRoute?() }
    }
    func tune(_ options: SoundOptions, device: OutputDevice, correction: Double) {
        let p = options.enabled ? options.profile(device) : Equalizer()
        source.pan = Float(max(-1, min(1, p.balance)))
        eq.globalGain = Float(max(-60, min(24, p.preamp + correction)))
        for (i, b) in eq.bands.enumerated() {
            b.filterType = .parametric
            b.frequency = Float(min(file.processingFormat.sampleRate * 0.48, max(20, p.frequencies[i])))
            b.bandwidth = Float(2 * asinh(0.5 / max(0.3, p.q[i])) / log(2))
            b.gain = Float(min(12, max(-12, p.gain[i])))
            b.bypass =
                !options.enabled || p.gain[i] == 0 || p.frequencies[i] >= file.processingFormat.sampleRate * 0.49
        }
        eq.bypass = !options.enabled && correction == 0
    }
    func play() -> Bool {
        if playing && source.isPlaying && engine.isRunning { return true }
        if anchor >= duration { anchor = 0 }
        do {
            if !engine.isRunning { try engine.start() }
            schedule()
            return playing
        } catch {
            onError?(error.localizedDescription)
            return false
        }
    }
    private func schedule() {
        generation += 1
        let token = generation
        source.stop()
        let rate = file.processingFormat.sampleRate
        let start = AVAudioFramePosition(((item.begin + anchor) * rate).rounded())
        let stop = min(file.length, AVAudioFramePosition(((item.begin + (end ?? duration)) * rate).rounded()))
        let count = AVAudioFrameCount(clamping: max(0, stop - start))
        guard count > 0 else {
            playing = false
            Task { @MainActor [weak self] in if self?.generation == token { self?.onFinish?() } }
            return
        }
        if let studioTone {
            dsp=StudioDSP(studioTone,rate:rate)
            queuedUntil=start
            file.framePosition=start
            do {
                for _ in 0..<3 where queuedUntil<stop {try queueBuffer(token:token,stop:stop)}
            }catch{source.stop();playing=false;onError?(error.localizedDescription);return}
        }else{
        source.scheduleSegment(
            file, startingFrame: start, frameCount: count, at: nil, completionCallbackType: .dataPlayedBack
        ) { [weak self] _ in
            Task { @MainActor in
                guard let self, self.generation == token, self.playing else { return }
                self.anchor += Double(count) / rate
                if stop - start > Int64(count) {
                    self.schedule()
                    return
                }
                self.playing = false
                self.movie?.pause()
                self.onFinish?()
            }
        }
        }
        playing = true
        #if compiler(>=6.4)
            if #available(macOS 27, *) {
                do { try source.playAudio() } catch {
                    playing = false
                    engine.pause()
                    onError?(error.localizedDescription)
                    return
                }
            } else {
                source.play()
            }
        #else
            source.play()
        #endif
        syncVideo(force: true)
    }
    // Keep a bounded amount of processed PCM ahead. A seek invalidates old completions.
    private func queueBuffer(token:Int,stop:Int64)throws {
        let format=file.processingFormat
        let size=AVAudioFrameCount(min(stop-queuedUntil,Int64(format.sampleRate*0.45)))
        guard size>0,let buffer=AVAudioPCMBuffer(pcmFormat:format,frameCapacity:size) else{throw ToolFailure(message:"음향 버퍼 생성 실패")}
        try file.read(into:buffer,frameCount:size)
        guard buffer.frameLength>0 else{throw ToolFailure(message:"오디오를 읽을 수 없습니다.")}
        queuedUntil += Int64(buffer.frameLength)
        dsp?.process(buffer)
        let last=queuedUntil>=stop || buffer.frameLength<size
        if last {queuedUntil=stop}
        source.scheduleBuffer(buffer,completionCallbackType:last ? .dataPlayedBack:.dataConsumed){[weak self] _ in
            Task{@MainActor in
                guard let self,self.generation==token,self.playing else{return}
                if last {
                    self.anchor=self.end ?? self.duration;self.playing=false;self.movie?.pause();self.onFinish?()
                }else if self.queuedUntil<stop {
                    do{try self.queueBuffer(token:token,stop:stop)}
                    catch{self.pause();self.onError?(error.localizedDescription)}
                }
            }
        }
    }
    func seek(_ seconds: Double) {
        anchor = max(0, min(duration, seconds))
        if playing { schedule() } else { syncVideo(force: true) }
    }
    func pause() {
        anchor = currentTime
        generation += 1
        playing = false
        source.stop()
        movie?.pause()
        engine.pause()
    }
    private var hasTap = false
    func meter(_ meter: BandMeter?) {
        if hasTap {
            eq.removeTap(onBus: 0)
            hasTap = false
        }
        guard let meter else { return }
        let format = eq.outputFormat(forBus: 0)
        guard format.commonFormat == .pcmFormatFloat32 else { return }
        #if compiler(>=6.4)
            if #available(macOS 27, *) {
                do {
                    try eq.installAudioTap(onBus: 0, bufferSize: 4096, format: nil) { buffer, _ in
                        buffer.withUnsafeAudioBufferList {
                            meter.measure($0, rate: buffer.format.sampleRate, frames: buffer.frameLength)
                        }
                    }
                    hasTap = true
                } catch {}
            } else {
                installLegacyMeter(meter)
            }
        #else
            installLegacyMeter(meter)
        #endif
    }
    @available(macOS, deprecated: 27.0)
    private func installLegacyMeter(_ meter: BandMeter) {
        eq.installTap(onBus: 0, bufferSize: 4096, format: nil) { buffer, _ in
            meter.measure(buffer.audioBufferList, rate: buffer.format.sampleRate, frames: Int(buffer.frameLength))
        }
        hasTap = true
    }
    func stop() {
        meter(nil)
        configuration = nil
        pause()
        engine.stop()
        showVideo(false)
    }
    func restartAfterRoute(at seconds: Double, resume: Bool) {
        pause()
        anchor = seconds
        if resume && !play() { onError?("새 출력 장치에서 오디오를 시작하지 못했습니다.") }
    }
    func showVideo(_ visible: Bool) {
        guard visible && item.video == true else {
            movieFailure = nil
            movie?.pause()
            movie?.replaceCurrentItem(with: nil)
            movie = nil
            return
        }
        guard movie == nil else { return }
        let av = AVPlayerItem(url: item.url)
        let player = AVPlayer(playerItem: av)
        player.isMuted = true
        player.volume = 0
        player.automaticallyWaitsToMinimizeStalling = false
        movie = player
        movieFailure = av.observe(\.status, options: [.initial, .new]) { [weak self] av, _ in
            Task { @MainActor in
                guard let self, self.movie?.currentItem === av else { return }
                if av.status == .failed { self.onError?(av.error?.localizedDescription ?? "영상을 열지 못했습니다.") }
                if av.status == .readyToPlay { self.syncVideo(force: true) }
            }
        }
        syncVideo(force: true)
    }
    func syncVideo(force: Bool = false) {
        guard let movie else { return }
        let target = item.begin + currentTime
        if force || (movie.status == .readyToPlay && abs(movie.currentTime().seconds - target) > 0.16) {
            let tolerance = CMTime(seconds: force ? 0 : 0.04, preferredTimescale: 600)
            movie.seek(
                to: CMTime(seconds: target, preferredTimescale: 60000), toleranceBefore: tolerance,
                toleranceAfter: tolerance)
        }
        if playing && movie.rate == 0 { movie.playImmediately(atRate: tempo?.rate ?? 1) }
        if !playing { movie.pause() }
    }
}
