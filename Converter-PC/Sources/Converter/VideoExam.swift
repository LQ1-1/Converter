import AVFoundation
import CoreImage
import Foundation

struct ExamPage: Identifiable {
    let id = UUID()
    let time: CMTime
    let image: CGImage
}

enum ExamError: LocalizedError {
    case noVideo, noPages, invalidCrop, pdf

    var errorDescription: String? {
        switch self {
        case .noVideo: return "无法读取视频画面。"
        case .noPages: return "没有找到稳定的页面。可以在时间轴上手动补帧。"
        case .invalidCrop: return "裁剪范围太小，请重新选择。"
        case .pdf: return "无法生成 PDF。"
        }
    }

    var englishDescription: String {
        switch self {
        case .noVideo: return "Could not read video frames."
        case .noPages: return "No stable pages were found. You can add frames from the timeline."
        case .invalidCrop: return "The crop area is too small. Select a larger area."
        case .pdf: return "Could not create the PDF."
        }
    }
}

struct VideoExam {
    let url: URL
    private var asset: AVURLAsset { AVURLAsset(url: url) }

    func preview() async throws -> (CGImage, Double) {
        let duration = try await asset.load(.duration).seconds
        guard duration.isFinite, duration > 0 else { throw ExamError.noVideo }
        return (try await page(at: 0, crop: Self.full).image, duration)
    }

    static let full = CGRect(x: 0, y: 0, width: 1, height: 1)

    func page(at seconds: Double, crop: CGRect) async throws -> ExamPage {
        let generator = AVAssetImageGenerator(asset: asset)
        generator.appliesPreferredTrackTransform = true
        generator.requestedTimeToleranceAfter = .zero
        generator.requestedTimeToleranceBefore = .zero
        let result = try await generator.image(at: CMTime(seconds: seconds, preferredTimescale: 600))
        return ExamPage(time: result.actualTime, image: try Self.crop(result.image, to: crop))
    }

    func extract(
        crop: CGRect,
        progress: @Sendable (Double) -> Void
    ) async throws -> [ExamPage] {
        let asset = self.asset
        guard let track = try await asset.loadTracks(withMediaType: .video).first else {
            throw ExamError.noVideo
        }
        let transform = try await track.load(.preferredTransform)
        let duration = try await asset.load(.duration).seconds
        let reader = try AVAssetReader(asset: asset)
        let output = AVAssetReaderTrackOutput(track: track, outputSettings: [
            kCVPixelBufferPixelFormatTypeKey as String: kCVPixelFormatType_420YpCbCr8BiPlanarVideoRange
        ])
        output.alwaysCopiesSampleData = false
        reader.add(output)
        guard reader.startReading() else { throw reader.error ?? ExamError.noVideo }
        defer { reader.cancelReading() }

        let context = CIContext(options: [.cacheIntermediates: false])
        var nextSample = 0.0
        var accepted: [UInt8]?
        var candidate: [UInt8]?
        var candidateSince = 0.0
        var pages: [ExamPage] = []
        while true {
            try Task.checkCancellation()
            let hasFrame = try autoreleasepool {
                guard let sample = output.copyNextSampleBuffer() else { return false }
                let time = CMSampleBufferGetPresentationTimeStamp(sample)
                guard time.seconds >= nextSample,
                      let buffer = CMSampleBufferGetImageBuffer(sample) else { return true }
                nextSample = time.seconds + 0.24
                progress(min(1, time.seconds / duration))

                let oriented = CIImage(cvPixelBuffer: buffer).transformed(by: transform)
                let extent = oriented.extent
                let bounds = CGRect(
                    x: extent.minX + crop.minX * extent.width,
                    y: extent.minY + (1 - crop.maxY) * extent.height,
                    width: crop.width * extent.width, height: crop.height * extent.height
                ).integral
                guard bounds.width >= 8, bounds.height >= 8 else { throw ExamError.invalidCrop }
                let region = oriented.cropped(to: bounds)
                    .transformed(by: CGAffineTransform(translationX: -bounds.minX, y: -bounds.minY))
                let signature = Self.signature(region, context: context)
                if let accepted, !Self.differs(signature, accepted) {
                    candidate = nil
                    return true
                }
                if let candidate, !Self.differs(signature, candidate) {
                    if time.seconds - candidateSince >= 0.72,
                       let image = context.createCGImage(region, from: region.extent) {
                        pages.append(ExamPage(time: time, image: image))
                        accepted = signature
                        selfProgress(pages.count, time.seconds)
                    }
                } else {
                    candidate = signature
                    candidateSince = time.seconds
                }
                return true
            }
            if !hasFrame { break }
        }
        if reader.status == .failed { throw reader.error ?? ExamError.noVideo }
        progress(1)
        return pages
    }

    private func selfProgress(_ count: Int, _ time: Double) {
        #if DEBUG
        if CommandLine.arguments.contains("--extract") {
            print("Page \(count) at \(String(format: "%.2f", time)) s")
        }
        #endif
    }

    // A local change can be an answer marker. Compare tiles as well as whole-page change.
    private static let columns = 240
    private static let rows = 136

    private static func signature(_ image: CIImage, context: CIContext) -> [UInt8] {
        let scaled = image.transformed(by: CGAffineTransform(
            scaleX: CGFloat(columns) / image.extent.width,
            y: CGFloat(rows) / image.extent.height
        ))
        var bytes = [UInt8](repeating: 0, count: columns * rows)
        bytes.withUnsafeMutableBytes {
            context.render(scaled, toBitmap: $0.baseAddress!, rowBytes: columns,
                           bounds: CGRect(x: 0, y: 0, width: columns, height: rows),
                           format: .L8, colorSpace: CGColorSpaceCreateDeviceGray())
        }
        return bytes
    }

    private static func differs(_ current: [UInt8], _ previous: [UInt8]) -> Bool {
        let tile = 8
        var total = 0
        for y in stride(from: 0, to: rows, by: tile) {
            for x in stride(from: 0, to: columns, by: tile) {
                var changed = 0
                var strength = 0
                for row in y..<(y + tile) {
                    for column in x..<(x + tile) {
                        let index = row * columns + column
                        let delta = abs(Int(current[index]) - Int(previous[index]))
                        if delta >= 22 {
                            changed += 1
                            strength += delta
                        }
                    }
                }
                if changed >= 5 && strength >= 260 { return true }
                total += changed
            }
        }
        return total >= 55
    }

    static func crop(_ image: CGImage, to crop: CGRect) throws -> CGImage {
        let rect = CGRect(
            x: crop.minX * CGFloat(image.width), y: crop.minY * CGFloat(image.height),
            width: crop.width * CGFloat(image.width), height: crop.height * CGFloat(image.height)
        ).integral
        guard rect.width >= 8, rect.height >= 8, let result = image.cropping(to: rect) else {
            throw ExamError.invalidCrop
        }
        return result
    }

    func export(_ pages: [ExamPage], to directory: URL) throws -> URL {
        guard !pages.isEmpty else { throw ExamError.noPages }
        let data = NSMutableData()
        guard let consumer = CGDataConsumer(data: data as CFMutableData),
              let pdf = CGContext(consumer: consumer, mediaBox: nil, nil) else { throw ExamError.pdf }
        for page in pages {
            var box = CGRect(x: 0, y: 0, width: page.image.width, height: page.image.height)
            let pageBox = Data(bytes: &box, count: MemoryLayout<CGRect>.size)
            pdf.beginPDFPage([kCGPDFContextMediaBox: pageBox] as CFDictionary)
            pdf.draw(page.image, in: box)
            pdf.endPDFPage()
        }
        pdf.closePDF()
        guard data.length > 0 else { throw ExamError.pdf }

        let stem = url.deletingPathExtension().lastPathComponent
        var number = 0
        while true {
            let suffix = number == 0 ? "" : String(number)
            let target = directory.appendingPathComponent(stem + suffix + ".pdf")
            do {
                try (data as Data).write(to: target, options: .withoutOverwriting)
                return target
            } catch let error as CocoaError where error.code == .fileWriteFileExists {
                number += 1
            }
        }
    }
}
