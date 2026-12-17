import SwiftUI

/// Android's single call screen + overflow menu becomes a TabView (Apple HIG): Chat, Call, Browser, Live, More.
struct RootView: View {
    @EnvironmentObject var model: AppModel

    var body: some View {
        TabView(selection: $model.selectedTab) {
            ChatView()
                .tabItem { Label("Chat", systemImage: "bubble.left.and.bubble.right") }
                .tag(AppModel.Tab.chat)
            CallView()
                .tabItem { Label("Call", systemImage: "phone.fill") }
                .tag(AppModel.Tab.call)
            AgentBrowserView()
                .tabItem { Label("Browser", systemImage: "safari") }
                .tag(AppModel.Tab.browser)
            LiveStudioView()
                .tabItem { Label("Live", systemImage: "dot.radiowaves.left.and.right") }
                .tag(AppModel.Tab.live)
            MoreView()
                .tabItem { Label("More", systemImage: "ellipsis.circle") }
                .tag(AppModel.Tab.more)
        }
        .alert(model.confirmation?.title ?? "", isPresented: Binding(get: { model.confirmation != nil }, set: { if !$0 { model.confirmation?.done(false); model.confirmation = nil } }),
               presenting: model.confirmation) { c in
            Button(c.action) { c.done(true); model.confirmation = nil }
            Button("Cancel", role: .cancel) { c.done(false); model.confirmation = nil }
        } message: { c in
            Text(c.message)
        }
    }
}

/// A small explanation row used where iOS can't do what Android does.
struct UnavailableNote: View {
    let text: String
    var body: some View {
        Label { Text(text).font(.footnote).foregroundStyle(.secondary) } icon: { Image(systemName: "info.circle").foregroundStyle(.secondary) }
    }
}
