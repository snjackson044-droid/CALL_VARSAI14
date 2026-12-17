// swift-tools-version:5.9
// Linux/macOS check of the pure-logic layer (ios/CallVars/Core) and its unit tests, without Xcode.
// The iOS app itself is generated from project.yml with XcodeGen; this package only proves the ported rules.
import PackageDescription

let package = Package(
    name: "CallVarsCore",
    products: [.library(name: "CallVarsCore", targets: ["CallVarsCore"])],
    targets: [
        .target(name: "CallVarsCore", path: "CallVars/Core"),
        .testTarget(name: "CallVarsCoreTests", dependencies: ["CallVarsCore"], path: "CallVarsTests"),
    ]
)
