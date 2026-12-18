import SwiftUI

struct LocalTV: View {
    @EnvironmentObject private var account: Account
    @State private var zip = ""
    @State private var editing = false
    @State private var message = ""
    @State private var selectedID: String?
    @State private var returnID: String?
    @State private var query = ""
    @State private var index: [LocalStationFeed] = []
    private var scope: String { account.generation.uuidString+":"+String(account.profile) }
    private var selected: LocalStationMatch? { account.localMatches.first { $0.id == selectedID } }
    private var results: [Channel] {
        guard let selected else { return [] }
        let term=query.trimmingCharacters(in:.whitespaces).uppercased()
        if term.isEmpty { return selected.channels }
        return Array(index.lazy.filter { $0.words.contains(term) }.prefix(150).map { $0.channel })
    }
    var body: some View {
        VStack(alignment:.leading,spacing:24) {
            if let selected {
                picker(selected)
            } else {
                stationList
            }
        }.padding(.horizontal,36).padding(.vertical,26)
            .frame(maxWidth:.infinity,maxHeight:.infinity,alignment:.topLeading)
            .background(Color(red:16/255,green:16/255,blue:21/255).ignoresSafeArea())
            .task(id:scope) {
                selectedID=nil; returnID=nil; query=""; message=""; zip=account.zip
                index=StationMatcher.index(account.channels)
                if account.zip.isEmpty && !account.localLoading { await lookup(nil) }
            }
            .onChange(of:account.channels) { _,channels in index=StationMatcher.index(channels) }
            .onChange(of:account.zip) { _,value in zip=value; editing=value.isEmpty }
    }
    private var stationList: some View {
        VStack(alignment:.leading,spacing:24) {
            VStack(alignment:.leading,spacing:4) {
                Text("Local").font(.system(size:52,weight:.bold))
                Text(account.localArea.isEmpty ? "Find nearby stations by US ZIP code" : account.localArea)
                    .font(.system(size:28)).foregroundStyle(LocalStationRow.muted)
            }
            if editing || (account.zip.isEmpty && !account.localLoading) {
                HStack(spacing:20) {
                    TextField("ZIP code",text:$zip).frame(maxWidth:320)
                        .onChange(of:zip) { _,value in zip=String(value.filter { $0 >= "0" && $0 <= "9" }.prefix(5)) }
                    Button(account.localLoading ? "Saving..." : "Save ZIP") { Task { await lookup(zip) } }.disabled(account.localLoading)
                    if !account.zip.isEmpty { Button("Cancel") { zip=account.zip; editing=false; message="" } }
                }
            } else if !account.zip.isEmpty {
                HStack(spacing:24) {
                    Text("ZIP "+account.zip).font(.system(size:28)).foregroundStyle(LocalStationRow.muted)
                    Button("Edit ZIP") { editing=true; message="" }.disabled(account.localLoading)
                }
            }
            if account.localLoading { Text("Loading stations...").foregroundStyle(LocalStationRow.muted) }
            if !message.isEmpty {
                Text(message).foregroundStyle(LocalStationRow.accent)
                Button("Retry") { Task { await lookup(nil) } }.disabled(account.localLoading)
            }
            if !account.localMatches.isEmpty {
                let matched=account.localMatches.filter { !$0.channels.isEmpty }.count
                Text("\(matched) matched · \(account.localMatches.count) stations and subchannels").font(.system(size:26)).foregroundStyle(LocalStationRow.muted)
                if account.channels.isEmpty { Text("Add a Live TV source to watch these stations.").foregroundStyle(LocalStationRow.accent) }
                ScrollViewReader { scroll in
                    ScrollView {
                        LazyVStack(spacing:16) {
                            ForEach(account.localMatches) { item in
                                LocalStationRow(number:item.station.number,logo:item.logo,title:item.station.title,detail:item.station.detail,
                                    action:item.channels.count == 1 ? "Play" : item.channels.isEmpty ? "Search" : "\(item.channels.count) feeds",
                                    focusInitially:item.id == (returnID ?? account.localMatches.first?.id)) {
                                    returnID=item.id
                                    if item.channels.count == 1 { account.run { try await account.play(item.channels[0]) } }
                                    else { query=""; selectedID=item.id }
                                }.id(item.id)
                            }
                        }.padding(4)
                    }.onAppear { if let returnID { scroll.scrollTo(returnID,anchor:.center) } }
                }
            } else if !account.zip.isEmpty && !account.localLoading && message.isEmpty {
                Text("No starred channels for this ZIP. Star channels in the account dashboard.").foregroundStyle(LocalStationRow.muted)
            }
        }.font(.system(size:26))
    }
    private func picker(_ item: LocalStationMatch) -> some View {
        VStack(alignment:.leading,spacing:24) {
            HStack(spacing:24) {
                Button("Back") { closePicker() }
                VStack(alignment:.leading) {
                    Text(item.station.call+"  "+item.station.network).font(.system(size:36,weight:.bold))
                    Text("Choose a channel from your lineup").foregroundStyle(LocalStationRow.muted)
                }
            }
            TextField("Search all my channels",text:$query).font(.system(size:26))
            if results.isEmpty { Text("No match yet. Search by call sign, network or city.").foregroundStyle(LocalStationRow.muted) }
            ScrollView {
                LazyVStack(spacing:16) {
                    ForEach(results) { channel in
                        LocalStationRow(number:item.station.number,logo:channel.logo,title:channel.name,detail:item.station.call,action:"Play") {
                            account.run { try await account.play(channel) }
                        }
                    }
                }.padding(4)
            }
        }.onExitCommand { closePicker() }
    }
    private func closePicker() { selectedID=nil; query="" }
    private func lookup(_ value: String?) async {
        let owner=scope
        message=""
        do {
            try await account.loadLocal(value)
            try Task.checkCancellation()
            guard owner == scope else { return }
            zip=account.zip; editing=zip.isEmpty; selectedID=nil
        } catch {
            if !Task.isCancelled && owner == scope { message=error.localizedDescription }
        }
    }
}

private struct LocalStationRow: View {
    static let accent=Color(red:1,green:171/255,blue:84/255)
    static let muted=Color(red:185/255,green:183/255,blue:195/255)
    let number, logo, title, detail, action: String
    var focusInitially = false
    let tap: () -> Void
    @FocusState private var focused: Bool
    var body: some View {
        Button(action:tap) {
            HStack(spacing:24) {
                AsyncImage(url:URL(string:logo)) { image in image.resizable().scaledToFit().padding(8) }
                    placeholder: { Text(number).font(.system(size:32,weight:.bold)).foregroundStyle(Self.accent) }
                    .frame(width:108,height:108).background(RoundedRectangle(cornerRadius:24).fill(Color(white:0.075))).accessibilityHidden(true)
                VStack(alignment:.leading,spacing:8) {
                    Text(title).font(.system(size:32,weight:.bold)).lineLimit(1)
                    Text(detail).font(.system(size:24)).foregroundStyle(Self.muted).lineLimit(1)
                }.frame(maxWidth:.infinity,alignment:.leading)
                Text(action).font(.system(size:28,weight:.bold)).foregroundStyle(Self.accent)
            }.padding(20).frame(maxWidth:.infinity,minHeight:154,alignment:.leading)
                .background(RoundedRectangle(cornerRadius:24).fill(focused ? Color(red:57/255,green:42/255,blue:36/255) : Color(red:32/255,green:33/255,blue:39/255)))
                .overlay(RoundedRectangle(cornerRadius:24).stroke(focused ? Self.accent : .clear,lineWidth:3))
                .foregroundStyle(.white)
        }.buttonStyle(LocalStationButtonStyle()).focusEffectDisabled().focused($focused)
            .onAppear { if focusInitially { focused=true } }
    }
}

private struct LocalStationButtonStyle: ButtonStyle {
    func makeBody(configuration: Configuration) -> some View { configuration.label }
}
