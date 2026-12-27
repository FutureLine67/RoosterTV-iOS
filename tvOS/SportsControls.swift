import SwiftUI

struct SportsPill: View {
    @Environment(\.guideSurface) private var surface
    let title: String
    var selected = false
    var focusInitially = false
    let action: () -> Void
    @FocusState private var focused: Bool
    var body: some View {
        Button(action:action) {
            Text(title).font(.system(size:22,weight:.semibold)).lineLimit(1)
                .padding(.horizontal,24).frame(height:62)
                .foregroundStyle(selected ? Color.black : Color.white)
                .background(Capsule().fill(selected ? Color.white : surface))
                .overlay(Capsule().stroke(focused ? Color.white : Color(white:0.3),lineWidth:2))
        }.buttonStyle(.plain).focusEffectDisabled().focused($focused).padding(4)
            .onAppear { if focusInitially { focused = true } }
    }
}

struct SportsActionRow: View {
    @Environment(\.guideSurface) private var surface
    let title, trailing: String
    let action: () -> Void
    @FocusState private var focused: Bool
    var body: some View {
        Button(action:action) {
            HStack { Text(title); Spacer(); Text(trailing).bold() }
                .font(.system(size:22)).padding(.horizontal,20).frame(height:64)
                .foregroundStyle(.white)
                .background(RoundedRectangle(cornerRadius:18).fill(surface))
                .overlay(RoundedRectangle(cornerRadius:18).stroke(focused ? Color.white : Color(white:0.27),lineWidth:2))
        }.buttonStyle(.plain).focusEffectDisabled().focused($focused).padding(4)
    }
}

struct SportsIcon: View {
    let title, symbol: String
    let action: () -> Void
    @FocusState private var focused: Bool
    var body: some View {
        Button(action:action) {
            Image(systemName:symbol).font(.system(size:24)).frame(width:62,height:62)
                .foregroundStyle(.white).background(Circle().fill(Color(white:0.12)))
                .overlay(Circle().stroke(focused ? Color.white : Color(white:0.3),lineWidth:2))
        }.buttonStyle(.plain).focusEffectDisabled().focused($focused).padding(4).accessibilityLabel(title)
    }
}
