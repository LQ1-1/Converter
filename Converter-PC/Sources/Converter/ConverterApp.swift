import AVFoundation
import AppKit
import SwiftUI
import UniformTypeIdentifiers

@main
struct ConverterApp: App {
    static func main() {
        let args = CommandLine.arguments
        guard args.count == 4, args[1] == "--extract" else {
            NSApplication.shared.setActivationPolicy(.regular)
            if Bundle.main.object(forInfoDictionaryKey: "CFBundleIconFile") == nil,
               let iconURL = Bundle.module.url(forResource: "AppIcon", withExtension: "icns"),
               let icon = NSImage(contentsOf: iconURL) {
                NSApplication.shared.applicationIconImage = icon
            }
            NSApplication.shared.activate(ignoringOtherApps: true)
            Self.runApp()
            return
        }
        Task.detached {
            do {
                let video = VideoExam(url: URL(fileURLWithPath: args[2]))
                let pages = try await video.extract(crop: VideoExam.full) { _ in }
                print(try video.export(pages, to: URL(fileURLWithPath: args[3])).path)
                exit(0)
            } catch {
                FileHandle.standardError.write(Data("\(error.localizedDescription)\n".utf8))
                exit(1)
            }
        }
        dispatchMain()
    }

    private static func runApp() {
        typealias Lifecycle = ConverterWindow
        Lifecycle.main()
    }

    var body: some Scene { WindowGroup { ExamWorkspace() } }
}

private struct ConverterWindow: App {
    var body: some Scene {
        WindowGroup("Converter") {
            ExamWorkspace().frame(minWidth: 900, minHeight: 640)
        }
        .defaultSize(width: 1120, height: 760)
    }
}

private struct ExamWorkspace: View {
    @AppStorage("appearance.english") private var english = false
    @AppStorage("appearance.night") private var night = false

    private enum Status {
        case selectCrop, cancelled, saved, error(Error)
    }

    @State private var video: VideoExam?
    @State private var duration = 0.0
    @State private var position = 0.0
    @State private var preview: CGImage?
    @State private var exactFrame: ExamPage?
    @State private var crop = VideoExam.full
    @State private var dragCrop: CGRect?
    @State private var collection: [ExamPage]?
    @State private var progress: Double?
    @State private var status: Status?
    @State private var running: Task<Void, Never>?
    @State private var isTargeted = false
    @State private var showExportFolder = false
    @State private var exported: URL?
    @State private var allowDrop = true

    var body: some View {
        VStack(alignment: .leading, spacing: 14) {
            HStack {
                Text("Converter").font(.title2.bold())
                Spacer()
                if let video { Text(video.url.lastPathComponent).lineLimit(1).foregroundStyle(.secondary) }
                settingsMenu
            }
            Divider()
            if let preview {
                HStack(alignment: .top, spacing: 20) {
                    VStack(spacing: 12) {
                        frameView(preview)
                        if collection != nil {
                            Slider(value: $position, in: 0...max(0.01, duration - 0.05))
                                .accessibilityLabel(localized("视频时间轴", "Video timeline"))
                            HStack {
                                Button { step(-1.0 / 30) } label: { Image(systemName: "backward.frame") }
                                Button { step(1.0 / 30) } label: { Image(systemName: "forward.frame") }
                                Text(clock(position)).monospacedDigit()
                                Spacer()
                                Button(localized("添加这一帧", "Add This Frame")) {
                                    guard let exactFrame else { return }
                                    collection?.append(exactFrame)
                                    collection?.sort { CMTimeCompare($0.time, $1.time) < 0 }
                                    exported = nil
                                }.disabled(exactFrame == nil)
                            }
                        } else {
                            HStack {
                                Button(localized("重置裁剪", "Reset Crop")) { crop = VideoExam.full }.disabled(progress != nil)
                                Spacer()
                                if progress != nil {
                                    Button(localized("取消提取", "Cancel Extraction")) { running?.cancel() }
                                } else {
                                    Button(localized("开始提取", "Extract Pages"), action: extract).buttonStyle(.borderedProminent)
                                }
                            }
                        }
                    }.frame(maxWidth: .infinity, maxHeight: .infinity)
                    if let collection { thumbnails(collection).frame(width: 320) }
                }
            } else {
                VStack(spacing: 14) {
                    Image(systemName: "film").font(.system(size: 46)).foregroundStyle(.secondary)
                    Text(localized("拖入本地视频", "Drop a local video here")).font(.title3.weight(.semibold))
                }
                .frame(maxWidth: .infinity, maxHeight: .infinity)
                .background(.quaternary.opacity(isTargeted ? 0.8 : 0.35), in: RoundedRectangle(cornerRadius: 14))
            }
            if let progress { ProgressView(localized("正在读取视频", "Reading video"), value: progress) }
            if let status { Text(statusText(status)).foregroundStyle(.secondary).textSelection(.enabled) }
            if let exported {
                Button(localized("在访达中显示 PDF", "Show PDF in Finder")) { NSWorkspace.shared.activateFileViewerSelecting([exported]) }
            }
        }
        .padding(20)
        .preferredColorScheme(night ? .dark : .light)
        .environment(\.locale, Locale(identifier: english ? "en" : "zh-Hans"))
        .onDrop(of: [.fileURL], isTargeted: $isTargeted) { providers in
            guard allowDrop, progress == nil, providers.count == 1, let provider = providers.first else {
                return false
            }
            provider.loadDataRepresentation(forTypeIdentifier: UTType.fileURL.identifier) { data, _ in
                guard let data, let url = URL(dataRepresentation: data, relativeTo: nil), url.isFileURL else { return }
                DispatchQueue.main.async { load(url) }
            }
            return true
        }
        .task(id: position) {
            guard collection != nil else { return }
            await seek()
        }
        .onDisappear { running?.cancel() }
        .fileImporter(isPresented: $showExportFolder, allowedContentTypes: [.folder]) { result in
            if case let .success(folder) = result { export(to: folder, canSelectFolder: true) }
        }
    }

    private var settingsMenu: some View {
        Menu(localized("设置", "Settings")) {
            Picker(localized("语言", "Language"), selection: $english) {
                Text("中文").tag(false)
                Text("English").tag(true)
            }
            Picker(localized("色调", "Theme"), selection: $night) {
                Text(localized("白天", "Day")).tag(false)
                Text(localized("黑夜", "Night")).tag(true)
            }
        }
        .fixedSize()
    }

    private func localized(_ chinese: String, _ englishText: String) -> String {
        english ? englishText : chinese
    }

    private func statusText(_ status: Status) -> String {
        switch status {
        case .selectCrop:
            return localized("拖动框选试卷区域，或使用整个画面。",
                             "Drag to select the exam area, or use the full frame.")
        case .cancelled:
            return localized("已取消提取。", "Extraction cancelled.")
        case .saved:
            return localized("已保存 PDF。", "PDF saved.")
        case let .error(error):
            if english, let examError = error as? ExamError { return examError.englishDescription }
            return error.localizedDescription
        }
    }

    private func frameView(_ image: CGImage) -> some View {
        GeometryReader { area in
            let scale = min(area.size.width / CGFloat(image.width), area.size.height / CGFloat(image.height))
            let width = CGFloat(image.width) * scale
            let height = CGFloat(image.height) * scale
            let selection = dragCrop ?? crop
            Image(decorative: image, scale: 1)
                .resizable()
                .frame(width: width, height: height)
                .overlay(alignment: .topLeading) {
                    Rectangle().strokeBorder(.cyan, lineWidth: 2)
                        .frame(width: width * selection.width, height: height * selection.height)
                        .offset(x: width * selection.minX, y: height * selection.minY)
                        .allowsHitTesting(false)
                }
                .gesture(DragGesture(minimumDistance: 4)
                    .onChanged { drag in
                        guard progress == nil, collection == nil else { return }
                        let x1 = min(max(drag.startLocation.x / width, 0), 1)
                        let x2 = min(max(drag.location.x / width, 0), 1)
                        let y1 = min(max(drag.startLocation.y / height, 0), 1)
                        let y2 = min(max(drag.location.y / height, 0), 1)
                        dragCrop = CGRect(x: min(x1, x2), y: min(y1, y2),
                                          width: abs(x1 - x2), height: abs(y1 - y2))
                    }
                    .onEnded { _ in
                        if let dragCrop, dragCrop.width >= 0.02, dragCrop.height >= 0.02 {
                            crop = dragCrop
                        }
                        dragCrop = nil
                    })
                .frame(maxWidth: .infinity, maxHeight: .infinity)
        }.background(.black.opacity(0.85), in: RoundedRectangle(cornerRadius: 8))
    }

    private func thumbnails(_ pages: [ExamPage]) -> some View {
        VStack(alignment: .leading, spacing: 12) {
            Text(localized("共 \(pages.count) 页", pages.count == 1 ? "1 page" : "\(pages.count) pages")).font(.headline)
            ScrollView {
                LazyVStack(spacing: 10) {
                    ForEach(Array(pages.enumerated()), id: \.element.id) { index, page in
                        HStack {
                            Image(decorative: page.image, scale: 1).resizable().scaledToFit()
                                .frame(width: 112, height: 72)
                            VStack(alignment: .leading) {
                                Text(localized("第 \(index + 1) 页", "Page \(index + 1)"))
                                Text(clock(page.time.seconds)).font(.caption.monospacedDigit())
                            }
                            Spacer()
                            Button {
                                collection?.removeAll { $0.id == page.id }
                                exported = nil
                            } label: { Image(systemName: "trash") }
                                .help(localized("删除该页", "Delete Page"))
                        }
                    }
                }
            }
            Button(localized("导出 PDF", "Export PDF")) {
                guard let video else { return }
                export(to: video.url.deletingLastPathComponent(), canSelectFolder: true)
            }
            .buttonStyle(.borderedProminent)
            .disabled(pages.isEmpty || !allowDrop)
        }
    }

    private func load(_ url: URL) {
        let incoming = VideoExam(url: url)
        running?.cancel()
        allowDrop = false
        running = Task {
            defer { allowDrop = true }
            do {
                let (image, length) = try await incoming.preview()
                video = incoming
                preview = image
                duration = length
                collection = nil
                exactFrame = nil
                crop = VideoExam.full
                position = 0
                exported = nil
                status = .selectCrop
            } catch { status = .error(error) }
        }
    }

    private func extract() {
        guard let video else { return }
        let region = crop
        progress = 0
        status = nil
        running = Task {
            defer { progress = nil }
            do {
                collection = try await video.extract(crop: region) { fraction in
                    DispatchQueue.main.async { if progress != nil { progress = fraction } }
                }
                status = collection?.isEmpty == true ? .error(ExamError.noPages) : nil
                await seek()
            } catch is CancellationError {
                status = .cancelled
            } catch { status = .error(error) }
        }
    }

    private func seek() async {
        guard let video else { return }
        exactFrame = nil
        do {
            let frame = try await video.page(at: position, crop: VideoExam.full)
            try Task.checkCancellation()
            preview = frame.image
            exactFrame = ExamPage(time: frame.time, image: try VideoExam.crop(frame.image, to: crop))
        } catch is CancellationError {
        } catch {
            if !Task.isCancelled { status = .error(error) }
        }
    }

    private func export(to folder: URL, canSelectFolder: Bool) {
        guard let video, let collection, allowDrop else { return }
        allowDrop = false
        status = nil
        Task {
            defer { allowDrop = true }
            do {
                exported = try await Task.detached(priority: .userInitiated) {
                    let hasAccess = folder.startAccessingSecurityScopedResource()
                    defer { if hasAccess { folder.stopAccessingSecurityScopedResource() } }
                    return try video.export(collection, to: folder)
                }.value
                status = .saved
            } catch {
                status = .error(error)
                showExportFolder = canSelectFolder
            }
        }
    }

    private func step(_ delta: Double) {
        position = min(max(position + delta, 0), max(0, duration - 0.05))
    }

    private func clock(_ time: Double) -> String {
        String(format: "%02d:%05.2f", Int(time) / 60, time.truncatingRemainder(dividingBy: 60))
    }
}
