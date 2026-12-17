import SwiftUI
import AVKit

struct ChannelList: View {
    @EnvironmentObject var account: Account
    let channels: [Channel]
    var body: some View {
        List(channels) { channel in
            Button { account.run { try await account.play(channel) } } label: {
                HStack {
                    AsyncImage(url:URL(string:channel.logo)) { image in image.resizable().scaledToFit() } placeholder: { Image(systemName:"tv") }.frame(width:110,height:65)
                    Text(channel.name)
                }
            }
        }.overlay { if channels.isEmpty { Text("No matching channels in your playlists.").foregroundStyle(.secondary) } }
    }
}

struct Listings: View {
    @EnvironmentObject var account: Account
    let cards: [Card]
    var body: some View {
        ScrollView {
            LazyVGrid(columns:[GridItem(.adaptive(minimum:470),spacing:40)],spacing:36) {
                ForEach(cards) { item in
                    NavigationLink { ChannelList(channels:item.channels).navigationTitle(item.title) } label: {
                        HStack(spacing:20) {
                            AsyncImage(url:URL(string:item.logo)) { image in image.resizable().scaledToFit() } placeholder: { Image(systemName:"antenna.radiowaves.left.and.right") }
                                .frame(width:94,height:80)
                            VStack(alignment:.leading) {
                                Text(item.title).bold().lineLimit(2)
                                Text(item.subtitle).font(.caption).lineLimit(1)
                                Text(item.channels.isEmpty ? "No match" : "\(item.channels.count) feeds").font(.caption).foregroundStyle(.orange)
                            }
                            Spacer()
                        }.frame(height:150)
                    }
                }
            }.padding(38)
        }
    }
}

struct Details: View {
    @EnvironmentObject var account: Account
    let show: Show
    @State private var episodes: [Row] = []
    @State private var choices: [Playing] = []
    @State private var message = ""
    func search(_ id:String) {
        account.run {
            choices = []; message = "Searching your sources…"
            choices = try await account.options(show.type,id,name:show.name)
            message = choices.isEmpty ? "No matching playable source." : "Choose a source"
        }
    }
    var body: some View {
        HStack {
            AsyncImage(url:URL(string:show.poster)) { image in image.resizable().scaledToFit() } placeholder: { ProgressView() }.frame(width:420)
            VStack {
                Text(show.name).font(.title)
                if show.type == "movie" { Button("Find sources") { search(show.id) } }
                else {
                    List(episodes.indices,id:\.self) { index in
                        let episode = episodes[index]
                        Button("S\(episode.text("season")) E\(episode.text("episode")) · \(episode.text("title"))") { search(episode.text("id")) }
                    }
                }
                Text(message).font(.caption)
                ForEach(choices.indices,id:\.self) { index in
                    Button("Play source \(index+1)") { account.playing = choices[index] }
                }
            }
        }.task {
            if show.type == "series" {
                let data = try? await account.object(cinema+"/meta/series/"+show.id+".json")
                episodes = (data?["meta"] as? Row)?.rows("videos") ?? []
            }
        }
    }
}

struct Watch: View {
    @EnvironmentObject var account: Account
    @Environment(\.dismiss) var dismiss
    let item: Playing
    @AppStorage("buffer") var buffer = 15
    @State private var player = AVPlayer()
    @State private var subtitles: [Row] = []
    @State private var cues: [(Double,Double,String)] = []
    @State private var caption = ""
    @State private var intro: (Double,Double)?
    @State private var showSkip = false
    @State private var tick: Any?
    @State private var showSubs = false
    @State private var subtitleProblem = ""
    func loadText(_ row:Row) async {
        guard let url = URL(string:row.text("url")), url.scheme == "https" else { return }
        do {
            let (data,_) = try await URLSession.shared.data(from:url)
            guard data.count < 4_000_000, let text = String(data:data,encoding:.utf8) else { throw Failure("Unsupported subtitle format.") }
            func second(_ time:String) -> Double? {
                let parts = time.trimmingCharacters(in:.whitespaces).replacingOccurrences(of:",",with:".").components(separatedBy:":").compactMap(Double.init)
                return parts.count == 3 ? parts[0]*3600+parts[1]*60+parts[2] : nil
            }
            cues = text.replacingOccurrences(of:"\r",with:"").components(separatedBy:"\n\n").compactMap { block -> (Double,Double,String)? in
                let lines = block.components(separatedBy:"\n")
                guard let line = lines.firstIndex(where:{$0.contains("-->")}) else { return nil }
                let pair = lines[line].components(separatedBy:"-->")
                guard pair.count == 2, let a = second(pair[0]), let b = second(pair[1]) else { return nil }
                return (a,b,lines.dropFirst(line+1).joined(separator:"\n"))
            }
            if cues.isEmpty { throw Failure("No readable subtitles in this track.") }
            showSubs = false
        } catch { subtitleProblem = "Track unavailable. Try another." }
    }
    func metadata() async {
        let parts = item.episode.components(separatedBy:":")
        let type = parts.count == 3 ? "series" : "movie"
        guard let id = parts.first, id.hasPrefix("tt") else { return }
        var query = "https://api.introdb.app/segments?imdb_id="+id
        if parts.count == 3 { query += "&season="+escape(parts[1])+"&episode="+escape(parts[2]) }
        if let data = try? await account.object(query), let segment = data["intro"] as? Row,
           let a = Double(segment.text("start_sec")), let b = Double(segment.text("end_sec")), b > a { intro = (a,b) }
        let results = try? await account.object(subs+"/subtitles/"+type+"/"+item.episode+".json")
        subtitles = results?.rows("subtitles") ?? []
    }
    var body: some View {
        ZStack(alignment:.bottom) {
            VideoPlayer(player:player).ignoresSafeArea()
            VStack(spacing:18) {
                if !caption.isEmpty { Text(caption).padding(12).background(.black.opacity(0.8)) }
                HStack {
                    if showSkip, let stop = intro?.1 {
                        Button("Skip intro") { player.seek(to:CMTime(seconds:stop,preferredTimescale:600)) }
                    }
                    if !subtitles.isEmpty { Button("OpenSubtitles") { showSubs.toggle() } }
                }
            }.padding(.bottom,130)
            if showSubs {
                VStack {
                    Text("OpenSubtitles").font(.title)
                    Text(subtitleProblem)
                    Button("Off") { cues = []; caption = ""; showSubs = false }
                    List(subtitles.indices,id:\.self) { index in
                        Button("\(subtitles[index].text("lang")) · Track \(index+1)") { Task { await loadText(subtitles[index]) } }
                    }
                }.padding(60).background(.black.opacity(0.96)).frame(width:700)
            }
        }
        .task {
            let asset = AVPlayerItem(url:item.url)
            asset.preferredForwardBufferDuration = Double(buffer)
            player.replaceCurrentItem(with:asset)
            tick = player.addPeriodicTimeObserver(forInterval:CMTime(seconds:0.25,preferredTimescale:600),queue:.main) { time in
                let value = time.seconds
                if let range = intro { showSkip = value >= range.0 && value < range.1 }
                caption = cues.first { $0.0 <= value && value < $0.1 }?.2 ?? ""
            }
            player.play()
            await metadata()
        }
        .onExitCommand { if showSubs { showSubs = false } else { dismiss() } }
        .onDisappear {
            player.pause()
            if let tick { player.removeTimeObserver(tick); self.tick = nil }
            player.replaceCurrentItem(with:nil)
        }
    }
}

struct Settings: View {
    @EnvironmentObject var account: Account
    @AppStorage("buffer") var buffer = 15
    @State private var message = ""
    @State private var kind = "Bug"
    var body: some View {
        List {
            Section("Playback") {
                Picker("Buffer",selection:$buffer) {
                    ForEach([0,5,15,30,60,90,150],id:\.self) { value in Text(value == 0 ? "Automatic" : "\(value) seconds").tag(value) }
                }
            }
            NavigationLink("Content & Discovery") { SourceSettings() }
            NavigationLink("About Me") {
                List {
                    Section {
                        Text("Thank you, Nuvio").font(.title).bold().foregroundStyle(.orange)
                        Text("Special thanks to NuvioMedia, Tapframe and the Nuvio contributors. Their work on Nuvio Mobile and NuvioTV helped make RoosterTV possible.")
                        Text("I’m FutureLine67. I maintain RoosterTV and connect the Apple TV app to the same account and playlists as the other apps.")
                    }
                    Section("Project credits") {
                        Text("Thanks to CoreyHayward for NuvioPlusIPTV-IOS and to homelessbrian for NuvioPlusIPTV and NuvioPlusIPTV-Mobile.")
                        Text("Cinemeta provides movie and series information. OpenSubtitles supplies subtitles, and IntroDB provides intro timings.")
                    }
                }.navigationTitle("About Me")
            }
            Section("Suggestions & Bugs") {
                Text("Reports go to private GitHub issues hourly. Leave out passwords, PINs and links.")
                Picker("Type",selection:$kind) { Text("Bug").tag("Bug"); Text("Suggestion").tag("Suggestion") }
                TextField("Describe what happened or what could improve",text:$message)
                Button("Send") {
                    account.run {
                        _ = try await account.request(site+"/api/feedback",["kind":kind,"platform":"tvOS","message":message])
                        message = ""; account.feedbackStatus = "Queued for hourly delivery."
                    }
                }.disabled(!(8...2000).contains(message.count))
                Text(account.feedbackStatus)
            }
            Button(account.guest ? "Leave guest mode" : "Sign out") { account.signOut() }
        }
    }
}
struct Home: View {
    @EnvironmentObject var account: Account
    @State private var zip = ""
    @State private var editingZip = false
    @State private var query = ""
    @State private var search = ""
    @State private var type = "movie"
    var body: some View {
        TabView {
            NavigationStack {
                VStack {
                    HStack {
                        TextField("Search your channels",text:$query)
                        Button("Refresh") { account.run { try await account.loadChannels() } }
                    }
                    ChannelList(channels:query.isEmpty ? account.channels : account.channels.filter{$0.name.localizedCaseInsensitiveContains(query)})
                }
            }.tabItem { Label("Live TV",systemImage:"tv") }
            if !account.guest {
                NavigationStack {
                    VStack {
                        HStack {
                            if account.zip.isEmpty || editingZip {
                                TextField("Five-digit ZIP",text:$zip)
                                Button("Save ZIP") { account.run { try await account.loadLocal(zip); editingZip = false } }
                                if !account.zip.isEmpty { Button("Cancel") { zip = account.zip; editingZip = false } }
                            } else {
                                Text("Local stations · " + account.zip)
                                Button("Edit ZIP") { editingZip = true }
                            }
                        }.padding(.horizontal,48)
                        Listings(cards:account.local)
                    }.onChange(of:account.zip,initial:true) { _,value in zip = value; editingZip = false }.onDisappear { editingZip = false; zip = account.zip }
                }.tabItem { Label("Local",systemImage:"location") }
                NavigationStack {
                    VStack {
                        Button("Refresh sports") { account.run { try await account.loadSports() } }
                        Listings(cards:account.sports)
                    }
                }.tabItem { Label("Sports",systemImage:"sportscourt") }
            }
            NavigationStack {
                VStack {
                    HStack {
                        TextField("Search movies and series",text:$search)
                        Button("Movies") { account.run { try await account.loadCatalog("movie",search) } }
                        Button("TV shows") { account.run { try await account.loadCatalog("series",search) } }
                    }
                    ScrollView {
                        LazyVGrid(columns:[GridItem(.adaptive(minimum:245),spacing:36)],spacing:32) {
                            ForEach(account.catalog) { entry in
                                NavigationLink { Details(show:entry) } label: {
                                    VStack {
                                        AsyncImage(url:URL(string:entry.poster)) { image in image.resizable().scaledToFit() } placeholder: { ProgressView() }.frame(height:290)
                                        Text(entry.name).font(.caption).lineLimit(1)
                                    }.frame(width:235)
                                }
                            }
                        }.padding(36)
                    }
                }
            }.tabItem { Label("Discover",systemImage:"film") }
            NavigationStack { Settings() }.tabItem { Label("Settings",systemImage:"gearshape") }
        }.fullScreenCover(item:$account.playing) { item in Watch(item:item) }
    }
}

struct Start: View {
    @StateObject private var account = Account()
    @State private var intro = true
    @State private var introPlayer = AVPlayer(url:Bundle.main.url(forResource:"rooster-tv-opening",withExtension:"mp4")!)
    @State private var email = ""
    @State private var password = ""
    @State private var pin = ""
    @State private var selected: Int?
    var body: some View {
        ZStack {
            Color(red:0.055,green:0.052,blue:0.08).ignoresSafeArea()
            if intro {
                VideoPlayer(player:introPlayer).ignoresSafeArea().allowsHitTesting(false).task {
                    introPlayer.play()
                    try? await Task.sleep(for:.seconds(6))
                    intro = false
                }.onReceive(NotificationCenter.default.publisher(for:AVPlayerItem.didPlayToEndTimeNotification,object:introPlayer.currentItem)) { _ in intro = false }
                 .onDisappear { introPlayer.pause() }
            } else if account.profile > 0 {
                if account.needsSource {
                    NavigationStack { SourceSettings() }
                } else { Home() }
            }
            else {
                VStack(spacing:24) {
                    Image("Brand").resizable().scaledToFit().frame(height:135)
                    if account.profiles.isEmpty {
                        TextField("Email",text:$email).textContentType(.emailAddress)
                        SecureField("Password",text:$password)
                        Button("Sign in") { account.run { defer { password = "" }; try await account.signIn(email,password) } }
                        Button("Continue as guest") { account.run { password = ""; try await account.openGuest() } }
                    } else if let index = selected {
                        SecureField("Profile PIN",text:$pin)
                        Button("Continue") { account.run { defer { pin = "" }; try await account.select(account.profiles[index],pin:pin); selected = nil } }
                        Button("Back") { selected = nil; pin = "" }
                    } else {
                        Text("Who's watching?").font(.title)
                        ForEach(account.profiles.indices,id:\.self) { index in
                            let row = account.profiles[index]
                            Button(row.text("name")) {
                                if row["pinEnabled"] as? Bool == true { selected = index }
                                else { account.run { try await account.select(row,pin:"") } }
                            }
                        }
                        Button("Sign out") { account.signOut() }
                    }
                }.frame(width:740)
            }
            if account.busy { ProgressView().padding().background(.black.opacity(0.75)) }
        }
        .disabled(account.busy)
        .preferredColorScheme(.dark).tint(.orange)
        .environmentObject(account)
        .alert("RoosterTV",isPresented:Binding(get:{!account.error.isEmpty},set:{ if !$0 { account.error = "" } })) { Button("OK") { account.error = "" } } message: { Text(account.error) }
    }
}
@main struct RoosterTV: App {
    var body: some Scene { WindowGroup { Start() } }
}
