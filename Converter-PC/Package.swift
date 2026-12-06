// swift-tools-version: 5.9
import PackageDescription

let package = Package(
    name: "Converter",
    platforms: [.macOS(.v13)],
    targets: [
        .executableTarget(
            name: "Converter",
            resources: [.copy("Resources/AppIcon.icns")]
        )
    ]
)
