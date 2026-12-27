import CoreGraphics
import Foundation
import ImageIO
import UniformTypeIdentifiers

// Run from the repository root with xcrun swift tools/GenerateIcons.swift.
func generate(edge: Int, path: String) {
    let colors = CGColorSpaceCreateDeviceRGB()
    let canvas = CGContext(
        data: nil, width: edge, height: edge, bitsPerComponent: 8, bytesPerRow: 0, space: colors,
        bitmapInfo: CGImageAlphaInfo.noneSkipLast.rawValue)!
    let scale = CGFloat(edge) / 1024
    canvas.scaleBy(x: scale, y: scale)
    canvas.translateBy(x: 0, y: 1024)
    canvas.scaleBy(x: 1, y: -1)

    func ink(_ v: Int) -> CGColor {
        CGColor(
            red: CGFloat(v >> 16) / 255, green: CGFloat((v >> 8) & 255) / 255, blue: CGFloat(v & 255) / 255,
            alpha: 1)
    }
    let sky = CGGradient(
        colorsSpace: colors, colors: [ink(0x57c7ff), ink(0x0474ee), ink(0x1250be)] as CFArray,
        locations: [0, 0.57, 1])!
    canvas.drawLinearGradient(
        sky, start: CGPoint(x: 200, y: 0), end: CGPoint(x: 740, y: 1024),
        options: [.drawsAfterEndLocation, .drawsBeforeStartLocation])
    func draw(_ color: Int, _ path: (CGContext) -> Void) {
        canvas.beginPath()
        path(canvas)
        canvas.closePath()
        canvas.setFillColor(ink(color))
        canvas.fillPath()
    }
    canvas.setFillColor(ink(0xffdc82))
    canvas.fillEllipse(in: CGRect(x: 616, y: 192, width: 171, height: 171))
    draw(0xffffff) { p in
        p.move(to: CGPoint(x: 222, y: 640))
        p.addCurve(
            to: CGPoint(x: 487, y: 168), control1: CGPoint(x: 366, y: 503), control2: CGPoint(x: 451, y: 285))
        p.addQuadCurve(to: CGPoint(x: 504, y: 172), control: CGPoint(x: 497, y: 151))
        p.addLine(to: CGPoint(x: 504, y: 639))
        p.addQuadCurve(to: CGPoint(x: 491, y: 651), control: CGPoint(x: 504, y: 651))
        p.addLine(to: CGPoint(x: 230, y: 651))
        p.addQuadCurve(to: CGPoint(x: 222, y: 640), control: CGPoint(x: 213, y: 651))
    }
    draw(0xcceeff) { p in
        p.move(to: CGPoint(x: 551, y: 326))
        p.addQuadCurve(to: CGPoint(x: 568, y: 323), control: CGPoint(x: 556, y: 314))
        p.addQuadCurve(to: CGPoint(x: 775, y: 641), control: CGPoint(x: 739, y: 493))
        p.addQuadCurve(to: CGPoint(x: 767, y: 651), control: CGPoint(x: 780, y: 651))
        p.addLine(to: CGPoint(x: 564, y: 651))
        p.addQuadCurve(to: CGPoint(x: 551, y: 639), control: CGPoint(x: 551, y: 651))
    }
    draw(0xffffff) { p in
        p.move(to: CGPoint(x: 164, y: 707))
        p.addQuadCurve(to: CGPoint(x: 179, y: 693), control: CGPoint(x: 159, y: 693))
        p.addLine(to: CGPoint(x: 845, y: 693))
        p.addQuadCurve(to: CGPoint(x: 858, y: 708), control: CGPoint(x: 864, y: 693))
        p.addQuadCurve(to: CGPoint(x: 680, y: 824), control: CGPoint(x: 783, y: 824))
        p.addLine(to: CGPoint(x: 347, y: 824))
        p.addQuadCurve(to: CGPoint(x: 164, y: 707), control: CGPoint(x: 228, y: 824))
    }
    let url = URL(fileURLWithPath: path)
    let destination = CGImageDestinationCreateWithURL(
        url as CFURL, UTType.png.identifier as CFString, 1, nil)!
    CGImageDestinationAddImage(destination, canvas.makeImage()!, nil)
    guard CGImageDestinationFinalize(destination) else { exit(1) }

}

generate(edge: 512, path: "app/src/main/ic_launcher-playstore.png")
generate(edge: 1024, path: "iosApp/NotionAccounting/Assets.xcassets/AppIcon.appiconset/AppIcon.png")
