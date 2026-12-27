import CoreGraphics
import Foundation
import ImageIO
import UniformTypeIdentifiers

// Keep Android's supplied 1.0 artwork byte-for-byte. iOS needs an opaque 1024 px rendition.
// Run from the repository root with xcrun swift tools/GenerateIcons.swift.
let original = URL(fileURLWithPath: "app/src/main/ic_launcher-playstore.png")
let output = URL(
    fileURLWithPath: "iosApp/NotionAccounting/Assets.xcassets/AppIcon.appiconset/AppIcon.png")
guard let source = CGImageSourceCreateWithURL(original as CFURL, nil),
    let image = CGImageSourceCreateImageAtIndex(source, 0, nil),
    let canvas = CGContext(
        data: nil, width: 1024, height: 1024, bitsPerComponent: 8, bytesPerRow: 0,
        space: CGColorSpaceCreateDeviceRGB(), bitmapInfo: CGImageAlphaInfo.noneSkipLast.rawValue),
    let destination = CGImageDestinationCreateWithURL(
        output as CFURL, UTType.png.identifier as CFString, 1, nil)
else { exit(1) }
let rect = CGRect(x: 0, y: 0, width: 1024, height: 1024)
canvas.setFillColor(CGColor(gray: 1, alpha: 1))
canvas.fill(rect)
canvas.interpolationQuality = .high
canvas.draw(image, in: rect)
guard let opaque = canvas.makeImage() else { exit(1) }
CGImageDestinationAddImage(destination, opaque, nil)
guard CGImageDestinationFinalize(destination) else { exit(1) }
