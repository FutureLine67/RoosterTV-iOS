import SwiftUI

private struct GuideSurfaceKey: EnvironmentKey {
    static let defaultValue: Color = Color(white:0.12)
}
extension EnvironmentValues {
    var guideSurface: Color {
        get { self[GuideSurfaceKey.self] }
        set { self[GuideSurfaceKey.self] = newValue }
    }
}

enum GuideAppearance {
    static func surface(_ level: String) -> Color {
        Color(red:14/255,green:14/255,blue:18/255).opacity(GuideDarkness.surface(level))
    }
    static func raised(_ level: String) -> Color {
        Color(red:0.1494,green:0.1494,blue:0.1635).opacity(GuideDarkness.raised(level))
    }
    static func info(_ level: String) -> Color {
        Color(red:14/255,green:14/255,blue:18/255).opacity(GuideDarkness.info(level))
    }
}
