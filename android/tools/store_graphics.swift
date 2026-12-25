// Draws the Play Console graphics from the launcher icon and the brand mark:
//   icon-512.png (512 x 512, 32-bit PNG) and feature-graphic-1024x500-{ko,en}.png (1024 x 500, no alpha).
// swiftc -O -o /tmp/store_graphics tools/store_graphics.swift
// /tmp/store_graphics app/src/main/res/drawable-nodpi/launcher_icon.png store-listing /tmp
import AppKit
import CoreGraphics
import ImageIO
import UniformTypeIdentifiers

let args = CommandLine.arguments
let launcher = args[1], out = args[2]
let space = CGColorSpace(name: CGColorSpace.sRGB)!
func rgb(_ hex: Int, _ a: CGFloat = 1) -> CGColor {
    CGColor(srgbRed: CGFloat(hex >> 16 & 255) / 255, green: CGFloat(hex >> 8 & 255) / 255, blue: CGFloat(hex & 255) / 255, alpha: a)
}
// The mark as the Android app draws it (res/drawable/brand.xml), on an 80-unit square.
func mark(_ c: CGContext, primary: CGColor, accent: CGColor) {
    c.setLineWidth(8.2); c.setLineCap(.round); c.setLineJoin(.round)
    let note = CGMutablePath()
    let cx = 27.2, cy = 49.65, r = 14.0, start = atan2(35.89 - cy, 29.8 - cx)
    for i in 0...240 {
        let a = start + (-2 * Double.pi - start) * Double(i) / 240
        let p = CGPoint(x: cx + r * cos(a), y: cy + r * sin(a))
        if i == 0 { note.move(to: p) } else { note.addLine(to: p) }
    }
    note.addLine(to: CGPoint(x: 41.2, y: 20.75))
    c.addPath(note); c.setStrokeColor(primary); c.strokePath()
    let flag = CGMutablePath()
    flag.move(to: CGPoint(x: 41.2, y: 20.75))
    flag.addQuadCurve(to: CGPoint(x: 46.8, y: 17.65), control: CGPoint(x: 41.2, y: 14.35))
    flag.addLine(to: CGPoint(x: 64.0, y: 27.65))
    flag.addQuadCurve(to: CGPoint(x: 64.0, y: 34.25), control: CGPoint(x: 69.6, y: 30.95))
    flag.addLine(to: CGPoint(x: 52.0, y: 41.25))
    c.addPath(flag); c.setStrokeColor(accent); c.strokePath()
}
func canvas(_ w: Int, _ h: Int, alpha: Bool) -> CGContext {
    let info = alpha ? CGImageAlphaInfo.premultipliedLast.rawValue : CGImageAlphaInfo.noneSkipLast.rawValue
    let c = CGContext(data: nil, width: w, height: h, bitsPerComponent: 8, bytesPerRow: 0, space: space, bitmapInfo: info)!
    c.translateBy(x: 0, y: CGFloat(h)); c.scaleBy(x: 1, y: -1)   // y runs down
    c.setShouldAntialias(true); c.interpolationQuality = .high
    return c
}
func save(_ c: CGContext, _ path: String) {
    let d = CGImageDestinationCreateWithURL(URL(fileURLWithPath: path) as CFURL, UTType.png.identifier as CFString, 1, nil)!
    CGImageDestinationAddImage(d, c.makeImage()!, nil); CGImageDestinationFinalize(d)
}
/// Where the drawing differs from the plate colour: left, top, right, bottom in pixels, y down.
func bounds(_ image: CGImage, plate: (Int, Int, Int)) -> CGRect {
    let w = image.width, h = image.height
    let c = CGContext(data: nil, width: w, height: h, bitsPerComponent: 8, bytesPerRow: w * 4, space: space, bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue)!
    c.setFillColor(CGColor(srgbRed: CGFloat(plate.0) / 255, green: CGFloat(plate.1) / 255, blue: CGFloat(plate.2) / 255, alpha: 1))
    c.fill(CGRect(x: 0, y: 0, width: w, height: h))
    c.draw(image, in: CGRect(x: 0, y: 0, width: w, height: h))
    let p = c.data!.bindMemory(to: UInt8.self, capacity: w * h * 4)
    var x0 = w, y0 = h, x1 = -1, y1 = -1
    for y in 0..<h { for x in 0..<w {
        let i = (y * w + x) * 4
        let d = abs(Int(p[i]) - plate.0) + abs(Int(p[i + 1]) - plate.1) + abs(Int(p[i + 2]) - plate.2)
        if d > 90 { x0 = min(x0, x); x1 = max(x1, x); y0 = min(y0, y); y1 = max(y1, y) }
    } }
    return CGRect(x: x0, y: y0, width: x1 - x0 + 1, height: y1 - y0 + 1)   // rows are stored top first
}
func load(_ path: String) -> CGImage {
    CGImageSourceCreateImageAtIndex(CGImageSourceCreateWithURL(URL(fileURLWithPath: path) as CFURL, nil)!, 0, nil)!
}

// 1. App icon. A launcher shows the middle 72 of the 108 units of the adaptive icon, so the store icon is that
//    part: the same plate colour and the mark at the same size and place.
let plate = (0xFA, 0xFC, 0xFF)
let fore = load(launcher)
let seen = bounds(fore, plate: plate)
let side = CGFloat(fore.width)
let k = 512 / (side * 2 / 3)
let want = CGRect(x: (seen.minX - side / 6) * k, y: (seen.minY - side / 6) * k, width: seen.width * k, height: seen.height * k)
// The mark's own bounds at one pixel a unit, measured the same way.
let probe = canvas(800, 800, alpha: true)
probe.setFillColor(rgb(0xFAFCFF)); probe.fill(CGRect(x: 0, y: 0, width: 800, height: 800))
probe.scaleBy(x: 10, y: 10); mark(probe, primary: rgb(0x1E2A40), accent: rgb(0x4870C2))
let own = bounds(probe.makeImage()!, plate: plate)
let unit = want.width / (own.width / 10)
let icon = canvas(512, 512, alpha: true)
icon.setFillColor(rgb(0xFAFCFF)); icon.fill(CGRect(x: 0, y: 0, width: 512, height: 512))
icon.translateBy(x: want.minX - own.minX / 10 * unit, y: want.minY - own.minY / 10 * unit); icon.scaleBy(x: unit, y: unit)
mark(icon, primary: rgb(0x1E2A40), accent: rgb(0x4870C2))
save(icon, out + "/icon-512.png")
let made = bounds(load(out + "/icon-512.png"), plate: plate)
print("launcher mark \(seen) of \(Int(side)); wanted \(want); made \(made)")
// The launcher's own pixels, cut the same way, to compare by eye.
let cut = canvas(512, 512, alpha: true)
cut.setFillColor(rgb(0xFAFCFF)); cut.fill(CGRect(x: 0, y: 0, width: 512, height: 512))
cut.saveGState(); cut.translateBy(x: 0, y: 512); cut.scaleBy(x: 1, y: -1)
cut.draw(fore, in: CGRect(x: -side / 6 * k, y: -side / 6 * k, width: side * k, height: side * k)); cut.restoreGState()
save(cut, args[3] + "/launcher-cut.png")

// 2. Feature graphic, 1024 x 500, no alpha. What matters sits in the middle; the lines at the sides may be cut.
func feature(_ name: String, head: String, headSize: CGFloat, sub: String) {
    let W: CGFloat = 1024, H: CGFloat = 500
    let c = canvas(1024, 500, alpha: false)
    c.setFillColor(rgb(0x16203A)); c.fill(CGRect(x: 0, y: 0, width: W, height: H))
    func glow(_ x: CGFloat, _ y: CGFloat, _ r: CGFloat, _ hex: Int, _ a: CGFloat) {
        let g = CGGradient(colorsSpace: space, colors: [rgb(hex, a), rgb(hex, 0)] as CFArray, locations: [0, 1])!
        c.drawRadialGradient(g, startCenter: CGPoint(x: x, y: y), startRadius: 0, endCenter: CGPoint(x: x, y: y), endRadius: r, options: [])
    }
    glow(90, -60, 620, 0x3A5C99, 1); glow(1010, 90, 520, 0xCE8044, 0.6); glow(470, 700, 520, 0x4A4273, 0.95)
    // Lines of a song at each side, clear of the words in the middle. One of them is being sung: lit as far as
    // the singing has come.
    func lines(_ left: Bool) {
        let rows: [(CGFloat, CGFloat, CGFloat)] = left
            ? [(66, 104, 0.09), (118, 150, 1), (170, 88, 0.22), (222, 132, 0.26), (274, 116, 0.22), (326, 150, 0.15), (378, 92, 0.10), (430, 136, 0.06)]
            : [(66, 128, 0.09), (118, 92, 0.15), (170, 146, 0.22), (222, 108, 0.26), (274, 150, 0.22), (326, 96, 0.15), (378, 138, 0.10), (430, 112, 0.06)]
        for (y, length, light) in rows {
            let x = left ? 44 : W - 44 - length
            let bar = CGPath(roundedRect: CGRect(x: x, y: y, width: length, height: 14), cornerWidth: 7, cornerHeight: 7, transform: nil)
            if light == 1 {
                c.addPath(bar); c.setFillColor(rgb(0xFFFFFF, 0.30)); c.fillPath()
                c.saveGState(); c.addPath(bar); c.clip()
                c.setFillColor(rgb(0xFFFFFF, 0.95)); c.fill(CGRect(x: x, y: y, width: length * 0.6, height: 14))
                c.restoreGState()
            } else { c.addPath(bar); c.setFillColor(rgb(0xFFFFFF, light)); c.fillPath() }
        }
    }
    lines(true); lines(false)
    let ns = NSGraphicsContext(cgContext: c, flipped: true)
    NSGraphicsContext.current = ns
    func font(_ size: CGFloat, _ weight: String) -> NSFont { NSFont(name: "AppleSDGothicNeo-" + weight, size: size)! }
    func text(_ s: String, _ f: NSFont, _ color: CGColor, kern: CGFloat) -> NSAttributedString {
        NSAttributedString(string: s, attributes: [.font: f, .foregroundColor: NSColor(cgColor: color)!, .kern: kern])
    }
    // The mark and the name, side by side in the middle.
    let brand = text("Cool Player", font(30, "SemiBold"), rgb(0xFFFFFF), kern: -0.8)
    let nameSize = brand.size(), markSide: CGFloat = 44, gap: CGFloat = 12
    let rowLeft = (W - (markSide + gap + nameSize.width)) / 2, rowTop: CGFloat = 150
    c.saveGState()
    let u = markSide / 68
    c.translateBy(x: rowLeft, y: rowTop); c.scaleBy(x: u, y: u); c.translateBy(x: -6.4, y: -5.3)
    mark(c, primary: rgb(0xEEF3FC), accent: rgb(0x82A6E8))
    c.restoreGState()
    brand.draw(at: CGPoint(x: rowLeft + markSide + gap, y: rowTop + (markSide - nameSize.height) / 2 + 1))
    let title = text(head, font(headSize, "Bold"), rgb(0xFFFFFF), kern: -headSize * 0.045)
    let titleSize = title.size()
    title.draw(at: CGPoint(x: (W - titleSize.width) / 2, y: 224))
    let line = text(sub, font(25, "Medium"), rgb(0xCBD5E6), kern: -0.5)
    let lineSize = line.size()
    line.draw(at: CGPoint(x: (W - lineSize.width) / 2, y: 224 + titleSize.height + 18))
    NSGraphicsContext.current = nil
    print("\(name): title \(Int(titleSize.width)) wide, from \(Int((W - titleSize.width) / 2)); sub \(Int(lineSize.width)) wide; ends at \(Int(196 + titleSize.height + 18 + lineSize.height))")
    save(c, out + "/" + name)
}
feature("feature-graphic-1024x500-ko.png", head: "늘 듣던 음악, 가사도 함께.", headSize: 60, sub: "실시간 가사 음악 플레이어")
feature("feature-graphic-1024x500-en.png", head: "Your music, lyrics in time.", headSize: 54, sub: "Offline music player with synced lyrics")
