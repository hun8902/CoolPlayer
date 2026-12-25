import SwiftUI
import AppKit

enum Appearance: String, CaseIterable, Identifiable {
    case system, light, dark
    var id: String { rawValue }
    var title: String { switch self { case .system: return "Mac 설정"; case .light: return "라이트"; case .dark: return "다크" } }
    var scheme: ColorScheme? { self == .system ? nil : self == .dark ? .dark : .light }
}
final class AppSettings: ObservableObject {
    private let defaults: UserDefaults?
    @Published var appearance: Appearance { didSet { save(appearance.rawValue, "appearance") } }
    @Published var volume: Double { didSet { save(volume, "volume") } }
    @Published var autoAdvance: Bool { didSet { save(autoAdvance, "autoAdvance") } }
    @Published var lyricOffset: Double { didSet { save(lyricOffset, "lyricOffset") } }
    @Published var outputFolder: String { didSet { save(outputFolder, "outputFolder") } }
    @Published var preset: AudioPreset { didSet { save(preset.rawValue, "preset") } }
    @Published var lyricSize: Double { didSet { save(lyricSize, "lyricSize") } }
    static let lyricSizes = 18.0...48.0
    @Published var importConverted: Bool { didSet { save(importConverted, "importConverted") } }

    init(defaults: UserDefaults? = .standard) {
        self.defaults = defaults
        appearance = Appearance(rawValue: defaults?.string(forKey: "soriq.appearance") ?? "light") ?? .light
        let level = defaults?.object(forKey: "soriq.volume") as? Double ?? 0.65
        volume = level.isFinite ? max(0, min(1, level)) : 0.65
        autoAdvance = defaults?.object(forKey: "soriq.autoAdvance") as? Bool ?? true
        let offset = defaults?.double(forKey: "soriq.lyricOffset") ?? 0
        lyricOffset = offset.isFinite ? max(-10, min(10, offset)) : 0
        let size = defaults?.object(forKey: "soriq.lyricSize") as? Double ?? 29
        lyricSize = size.isFinite ? max(Self.lyricSizes.lowerBound, min(Self.lyricSizes.upperBound, size)) : 29
        outputFolder = defaults?.string(forKey: "soriq.outputFolder") ?? ""
        preset = AudioPreset(rawValue: defaults?.string(forKey: "soriq.preset") ?? "original") ?? .original
        importConverted = defaults?.object(forKey: "soriq.importConverted") as? Bool ?? true
    }

    private func save(_ value: Any, _ key: String) { defaults?.set(value, forKey: "soriq." + key) }
}
enum Look {
    static let colors: [(name: String, color: Color)] = [
        ("기본 파랑", .brand), ("민트", .mint), ("남색", .indigo), ("분홍", .pink), ("주황", .orange), ("밝은 파랑", .blue),
    ]
    static var accent: Color { color(UserDefaults.standard.integer(forKey: "studioColor")) }
    static func color(_ i: Int) -> Color { colors.indices.contains(i) ? colors[i].color : .brand }
}
extension Color {
    static let brand = Color(red: 0.16, green: 0.38, blue: 0.90)
    /// The color picked in the settings.
    static var soriq: Color { Look.accent }
    static let canvas = Color(nsColor: .textBackgroundColor)
    static let surface = Color(nsColor: .controlBackgroundColor)
    static let line = Color(nsColor: .separatorColor).opacity(0.35)
}
struct BrandMark: View {
    var body: some View {
        Image("Logo").resizable().scaledToFit().accessibilityLabel("Cool Player")
    }
}
