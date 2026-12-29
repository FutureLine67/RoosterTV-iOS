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
        }.overlay { if channels.isEmpty { Recovery(emotion:"confused",message:"No matching channels. Try another search or refresh your sources.") } }
    }
}

struct Listings: View {
    @EnvironmentObject var account: Account
    let cards: [Card]
    var hideScores = false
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
                                if !hideScores && !item.score.isEmpty { Text(item.score).bold() }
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
    var resume: CatalogProgress? = nil
    @State private var episodes: [Row] = []
    @State private var choices: [Playing] = []
    @State private var message = ""
    func search(_ id: String, season: Int? = nil, episode: Int? = nil) {
        account.run {
            let session = account.generation, profile = account.profile
            choices = []; message = "Searching your sources…"
            let found: [Playing]
            #if STORE
            if let resume, resume.video == id {
                found = try await account.storeResumeOptions(resume)
            } else {
                found = try await account.options(show.type, id, name: show.name)
            }
            #else
            found = try await account.options(show.type, id, name: show.name)
            #endif
            let match = await account.progressShow(show)
            guard session == account.generation, profile == account.profile else { return }
            choices = found.map { source in
                guard let match, show.type == "movie" || (season != nil && (episode ?? 0) > 0) else { return source }
                let position = resume.flatMap { $0.video == id ? $0.position : nil } ?? 0
                let progress = CatalogProgress(show: match, season: season, episode: episode, position: position)
                return source.tracking(progress, profile: profile, session: session)
            }
            message = choices.isEmpty ? "No matching playable source." : "Choose a source"
        }
    }
    var body: some View {
        HStack {
            AsyncImage(url:URL(string:show.poster)) { image in image.resizable().scaledToFit() } placeholder: { ProgressView() }.frame(width:420)
            VStack {
                Text(show.name).font(.title)
                Button(account.containsInLibrary(show) ? "Remove from Library" : "Add to Library") {
                    account.run { try await account.toggleSaved(show) }
                }.disabled(!account.libraryReady || account.busy)
                if let resume {
                    Button("Find sources to resume") { search(resume.video, season: resume.season, episode: resume.episode) }
                } else if show.type == "movie" { Button("Find sources") { search(show.id) } }
                else {
                    List(episodes.indices,id:\.self) { index in
                        let episode = episodes[index]
                        Button("S\(episode.text("season")) E\(episode.text("episode")) · \(episode.text("title"))") { search(episode.text("id"), season: Int(episode.text("season")), episode: Int(episode.text("episode"))) }
                    }
                }
                Text(message).font(.caption)
                ForEach(choices.indices,id:\.self) { index in
                    let provider = choices[index].provider ?? ""
                    Button(provider.isEmpty ? "Play source \(index+1)" : "\(provider) · Source \(index+1)") {
                        account.playing = choices[index]
                    }
                }
            }
        }.task {
            if !account.libraryReady {
                do { try await account.refreshLibrary() }
                catch { if !Task.isCancelled { account.error = error.localizedDescription } }
            }
            if show.type == "series", resume == nil {
                #if FULL
                let data = try? await account.object(cinema+"/meta/series/"+show.id+".json")
                episodes = (data?["meta"] as? Row)?.rows("videos") ?? []
                #else
                do { episodes = try await account.storeEpisodes(show.id) }
                catch { message = error.localizedDescription }
                #endif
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
    @State private var failed = false
    @State private var subtitleProblem = ""
    @State private var historySaving = false
    @State private var historySaved = false
    @State private var lanProgressSavedAt = Date.distantPast
    @State private var lanProgressSave: Task<Void, Never>?
    @State private var lanCompletionQueued = false

    private func enqueueLANProgress(position: Double, duration: Double) {
        let previous = lanProgressSave
        lanProgressSave = Task { @MainActor in
            await previous?.value
            await account.saveCatalogProgress(item, position: position, duration: duration)
        }
    }
    @State private var connectAdapter: ConnectPlayerAdapter?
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
        #if FULL
        let results = try? await account.object(subs+"/subtitles/"+type+"/"+item.episode+".json")
        subtitles = results?.rows("subtitles") ?? []
        #endif
    }
    var body: some View {
        ZStack(alignment:.bottom) {
            VideoPlayer(player:player).ignoresSafeArea()
                .onReceive(NotificationCenter.default.publisher(for:AVPlayerItem.failedToPlayToEndTimeNotification)) { note in
                    if let playing = note.object as? AVPlayerItem, playing === player.currentItem {
                        failed = true
                        if let connectAdapter { Task { @MainActor in await connectAdapter.handleFailure("This stream stopped playing.") } }
                    }
                }
                .onReceive(NotificationCenter.default.publisher(for:AVPlayerItem.didPlayToEndTimeNotification)) { note in
                    if let playing = note.object as? AVPlayerItem, playing === player.currentItem, let connectAdapter {
                        Task { @MainActor in await connectAdapter.handlePlaybackEnded() }
                    } else if let playing = note.object as? AVPlayerItem, playing === player.currentItem,
                              item.lanSessionId != nil, !lanCompletionQueued {
                        let duration = playing.duration.seconds
                        guard duration.isFinite, duration > 0 else { return }
                        lanCompletionQueued = true
                        enqueueLANProgress(position: duration, duration: duration)
                        account.lanConnect?.advanceAfterCompletion(item)
                    }
                }
                .onReceive(player.publisher(for:\.status)) {
                    if $0 == .failed {
                        failed = true
                        if let connectAdapter { Task { @MainActor in await connectAdapter.handleFailure("This stream stopped playing.") } }
                    }
                }
                .onReceive(player.publisher(for:\.timeControlStatus)) { status in
                    connectAdapter?.statusChanged(status)
                    guard status == .playing, let history = item.liveHistory, item.connect == nil, !historySaving, !historySaved else { return }
                    historySaving = true
                    Task { @MainActor in
                        defer { historySaving = false }
                        do { try await account.saveGuideHistory(history); historySaved = true }
                        catch { /* A later playing transition can retry without interrupting TV. */ }
                    }
                }
                .overlay {
                    if failed {
                        VStack {
                            Recovery(emotion:"shocked",message:"This stream stopped playing.")
                            if item.connect == nil {
                                Button("Retry") { failed = false; player.replaceCurrentItem(with:AVPlayerItem(url:item.url)); player.play() }
                            }
                            Button("Back") { dismiss() }
                        }.padding(60).background(.black.opacity(0.9))
                    }
                }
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
            if let connectAdapter {
                ConnectPlayerOverlay(adapter: connectAdapter, dismiss: { dismiss() })
            }
        }
        .task {
            if let context = item.connect, let receiver = context.receiver {
                let adapter = ConnectPlayerAdapter(context: context)
                connectAdapter = adapter
                adapter.attach(player)
                receiver.activeAdapter = adapter
                let asset = context.makePlayerItem(buffer: Double(buffer))
                player.replaceCurrentItem(with: asset)
                tick = player.addPeriodicTimeObserver(forInterval:CMTime(seconds:0.25,preferredTimescale:600),queue:.main) { time in
                    let value = time.seconds
                    let duration = player.currentItem?.duration.seconds ?? 0
                    if value.isFinite {
                        caption = cues.first { $0.0 <= value && value < $0.1 }?.2 ?? ""
                    }
                    Task { @MainActor in
                        await adapter.tick(currentSeconds: value, durationSeconds: duration)
                    }
                }
                if context.startPositionMs > 0 {
                    _ = await player.seek(to: CMTime(seconds: Double(context.startPositionMs) / 1000, preferredTimescale: 600))
                }
                if Task.isCancelled { return }
                player.play()
                await adapter.loadTracks()
                return
            }
            let asset = AVPlayerItem(url:item.url)
            asset.preferredForwardBufferDuration = Double(buffer)
            player.replaceCurrentItem(with:asset)
            account.lanConnect?.attach(player, item: item)
            tick = player.addPeriodicTimeObserver(forInterval:CMTime(seconds:0.25,preferredTimescale:600),queue:.main) { time in
                let value = time.seconds
                if let range = intro { showSkip = value >= range.0 && value < range.1 }
                caption = cues.first { $0.0 <= value && value < $0.1 }?.2 ?? ""
                if item.lanSessionId != nil, item.progress != nil, !lanCompletionQueued,
                   player.timeControlStatus == .playing, Date().timeIntervalSince(lanProgressSavedAt) >= 30 {
                    lanProgressSavedAt = Date()
                    enqueueLANProgress(position: value, duration: player.currentItem?.duration.seconds ?? 0)
                }
            }
            if let position = item.progress?.position, position > 0 {
                await player.seek(to: CMTime(seconds: position, preferredTimescale: 600))
            }
            if Task.isCancelled { return }
            player.play()
            await metadata()
        }
        .onExitCommand {
            if let connectAdapter, connectAdapter.showInfo {
                connectAdapter.showInfo = false
            } else if let connectAdapter, connectAdapter.upNextTitle != nil {
                connectAdapter.cancelNext()
            } else if showSubs {
                showSubs = false
            } else {
                dismiss()
            }
        }
        .onDisappear {
            account.lanConnect?.detach(item: item)
            let position = player.currentTime().seconds
            let duration = player.currentItem?.duration.seconds ?? 0
            if let context = item.connect {
                let ms = position.isFinite ? max(0, Int(position * 1000)) : context.lastPositionMs
                let dms = duration.isFinite && duration > 0 ? Int(duration * 1000) : context.lastDurationMs
                if let tick { player.removeTimeObserver(tick); self.tick = nil }
                player.pause()
                if let adapter = connectAdapter, context.receiver?.activeAdapter === adapter {
                    context.receiver?.activeAdapter = nil
                }
                connectAdapter = nil
                player.replaceCurrentItem(with:nil)
                if !context.endedByServer && !context.finishSent && !context.ended {
                    Task { @MainActor in
                        await context.receiver?.finishPlayback(context: context, reason: "closed", positionMs: ms, durationMs: dms, state: "paused")
                    }
                }
                return
            }
            if item.lanSessionId == nil {
                Task { await account.saveCatalogProgress(item, position: position, duration: duration) }
            } else if !lanCompletionQueued {
                enqueueLANProgress(position: position, duration: duration)
            }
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
            if !account.guest {
                NavigationLink {
                    List {
                        NavigationLink("Edit current profile") { ProfileSettings() }
                        NavigationLink("Switch profile") { SettingsProfileChooser() }
                    }.navigationTitle("Current profile")
                } label: {
                    HStack {
                        Portrait(url: account.avatar(account.activeRow))
                            .frame(width: 64, height: 64)
                        Text(account.activeRow.text("name").isEmpty ? "Current profile" : account.activeRow.text("name"))
                        Text("Switch or edit profile").foregroundStyle(.secondary)
                    }
                }
            }
            NavigationLink("Content & Discovery") { SourceSettings() }
            NavigationLink("Rooster TV Connect") { ConnectSettingsView() }
            Section("Playback") {
                Picker("Buffer",selection:$buffer) {
                    ForEach([0,5,15,30,60,90,150],id:\.self) { value in Text(value == 0 ? "Automatic" : "\(value) seconds").tag(value) }
                }
            }
            AccountLink()
            Button("Check for Updates") { account.run { try await account.checkUpdates() } }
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
                        _ = try await account.request(backend+"/api/feedback",["kind":kind,"platform":"tvOS","message":message])
                        message = ""; account.feedbackStatus = "Queued for hourly delivery."
                    }
                }.disabled(!(8...2000).contains(message.count))
                Text(account.feedbackStatus)
            }
            Button(account.guest ? "Leave guest mode" : "Sign out") { account.signOut() }
        }
    }
}
struct SettingsProfileChooser: View {
    @EnvironmentObject var account: Account
    @Environment(\.dismiss) private var dismiss
    @State private var selected: Int?
    @State private var pin = ""

    var body: some View {
        List {
            if let index = selected, account.profiles.indices.contains(index) {
                let row = account.profiles[index]
                Text(row.text("name"))
                SecureField("Profile PIN", text: $pin)
                Button("Continue") { choose(row) }.disabled(pin.count != 4 || account.busy)
                Button("Back") { selected = nil; pin = "" }
            } else {
                ForEach(account.profiles.indices, id: \.self) { index in
                    let row = account.profiles[index]
                    Button {
                        if row["pinEnabled"] as? Bool == true {
                            selected = index
                            pin = ""
                        } else { choose(row) }
                    } label: {
                        HStack {
                            Portrait(url: account.avatar(row))
                            Text(row.text("name"))
                        }
                    }
                }
            }
        }.navigationTitle("Switch profile")
    }

    private func choose(_ row: Row) {
        account.run {
            defer { pin = "" }
            try await account.select(row, pin: pin)
            dismiss()
        }
    }
}

struct CatalogHome: View {
    @EnvironmentObject var account: Account
    @State private var watching: [CatalogProgress] = []
    @State private var movies: [Show] = []
    @State private var series: [Show] = []
    @State private var failure = ""
    @State private var reload = 0
    @FocusState private var focusedID: String?

    private func shelf(_ title: String, _ entries: [Show]) -> some View {
        VStack(alignment: .leading) {
            Text(title).font(.headline)
            ScrollView(.horizontal) {
                LazyHStack(spacing: 32) {
                    ForEach(entries) { entry in
                        NavigationLink { Details(show: entry) } label: {
                            AsyncImage(url: URL(string: entry.poster)) { image in
                                image.resizable().scaledToFill()
                            } placeholder: { Text(entry.name).lineLimit(2) }
                            .frame(width: 180, height: 270).clipped()
                        }
                        .buttonStyle(.card)
                        .focused($focusedID, equals: entry.type + entry.id)
                        .accessibilityLabel(entry.name)
                    }
                }.padding(16)
            }
        }
    }

    var body: some View {
        let hero = (movies + series).first { $0.type + $0.id == focusedID } ?? movies.first ?? series.first
        ScrollView {
            VStack(alignment: .leading, spacing: 24) {
                if let hero {
                    ZStack(alignment: .bottomLeading) {
                        GeometryReader { frame in
                            AsyncImage(url: URL(string: hero.background)) { image in
                                image.resizable().scaledToFill()
                            } placeholder: { Color.black }
                            .frame(width: frame.size.width, height: frame.size.height).clipped()
                        }
                        LinearGradient(colors: [.clear, .black], startPoint: .top, endPoint: .bottom)
                        VStack(alignment: .leading) {
                            Text(hero.name).font(.largeTitle).bold()
                            Text(hero.description).lineLimit(3).frame(maxWidth: 880, alignment: .leading)
                        }.padding(32)
                    }.frame(height: 360)
                }
                if !watching.isEmpty {
                    VStack(alignment: .leading) {
                        Text("Continue Watching").font(.headline)
                        ScrollView(.horizontal) {
                            LazyHStack(spacing: 24) {
                                ForEach(watching) { progress in
                                    NavigationLink {
                                        Details(show: progress.show, resume: progress)
                                    } label: {
                                        VStack(alignment: .leading) {
                                            Text(progress.show.name)
                                            if let season = progress.season, let episode = progress.episode {
                                                Text("S\(season) E\(episode)").font(.caption)
                                            }
                                        }
                                    }
                                }
                            }.padding(16)
                        }
                    }
                }
                if !movies.isEmpty { shelf("Popular - Movie", movies) }
                if !series.isEmpty { shelf("Popular - Series", series) }
                if !failure.isEmpty {
                    Text(failure)
                    Button("Retry") { reload += 1 }
                } else if hero == nil { ProgressView() }
            }
        }.task(id: account.generation.uuidString + account.catalogProgressRevision.uuidString) {
            watching = await account.loadCatalogProgress()
        }.task(id: reload) {
            failure = ""
            do {
                movies = try await account.catalogEntries("movie", "")
                series = try await account.catalogEntries("series", "")
                if movies.isEmpty && series.isEmpty { failure = "No titles available." }
            } catch { if !Task.isCancelled { failure = error.localizedDescription } }
        }
    }
}

private enum TVDestination: String, CaseIterable {
    case home = "Home", search = "Search", library = "Library", live = "Live TV"
    case local = "Local", sports = "Sports", calendar = "Calendar", settings = "Settings"
    var symbol: String {
        switch self {
        case .home: return "house"
        case .search: return "magnifyingglass"
        case .library: return "bookmark"
        case .live: return "tv"
        case .local: return "location"
        case .sports: return "sportscourt"
        case .calendar: return "calendar"
        case .settings: return "gearshape"
        }
    }
}

struct Home: View {
    @EnvironmentObject var account: Account
    @EnvironmentObject var connect: ConnectReceiver
    @State private var zip = ""
    @State private var editingZip = false
    @State private var query = ""
    @State private var search = ""
    @State private var selection = TVDestination.home
    @FocusState private var railFocus: TVDestination?

    var body: some View {
        HStack(spacing: 32) {
            VStack(alignment: .leading, spacing: 9) {
                ForEach(TVDestination.allCases, id: \.self) { destination in
                    Button {
                        selection = destination
                    } label: {
                        HStack(spacing: 14) {
                            Image(systemName: destination.symbol).frame(width: 38)
                            if railFocus != nil { Text(destination.rawValue).font(.headline) }
                        }.padding(.horizontal, 14).frame(maxWidth: .infinity, minHeight: 64, alignment: .leading)
                    }
                    .buttonStyle(.plain)
                    .focusEffectDisabled()
                    .foregroundStyle(railFocus == destination ? Color.black : Color.white)
                    .background(railFocus == destination ? Color.white : selection == destination ? Color.white.opacity(0.18) : .clear, in: Capsule())
                    .focused($railFocus, equals: destination)
                    .accessibilityLabel(destination.rawValue)
                }
            }.frame(width: railFocus == nil ? 72 : 250).focusSection()
            content.frame(maxWidth: .infinity, maxHeight: .infinity).focusSection()
        }.background(Color(white:0.04).ignoresSafeArea())
            .fullScreenCover(item:$account.playing) { item in Watch(item:item) }
            .overlay { ConnectApprovalOverlay() }
            .onChange(of: connect.navigationHomeToken) { _, _ in selection = .home }
            .onChange(of: connect.backToken) { _, _ in if selection != .home { selection = .home } }
    }

    @ViewBuilder private var content: some View {
        switch selection {
        case .home: NavigationStack { CatalogHome() }
        case .library: NavigationStack { SavedLibrary() }
        case .live:
            NavigationStack {
                VStack {
                    HStack {
                        TextField("Search your channels",text:$query)
                        Button("Refresh") { account.run { try await account.loadChannels() } }
                    }
                    TVGuide(channels:query.isEmpty ? account.channels : account.channels.filter{$0.name.localizedCaseInsensitiveContains(query)})
                }
            }
        case .calendar: NavigationStack { ReleaseCalendar().id(account.generation.uuidString+":"+String(account.profile)) }
        case .local:
            if account.guest { Text("Sign in to load your ZIP and local stations.") }
            else { NavigationStack { LocalTV().id(account.generation.uuidString+":"+String(account.profile)) } }
        case .sports:
            NavigationStack { SportsHub() }
        case .search:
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
                    }.overlay {
                        if account.catalog.isEmpty { Recovery(emotion:"sad",message:"Nothing here yet. Search for a movie or TV show.") }
                    }
                }
            }.task {
                if account.catalog.isEmpty && search.isEmpty {
                    do { try await account.loadCatalog("movie", "") }
                    catch { if !Task.isCancelled { account.error = error.localizedDescription } }
                }
            }
        case .settings: NavigationStack { Settings() }
        }
    }
}

struct Start: View {
    @StateObject private var account = Account()
    @StateObject private var connect = ConnectReceiver()
    @Environment(\.scenePhase) private var scenePhase
    @State private var intro = true
    @State private var email = ""
    @State private var password = ""
    @State private var pin = ""
    @State private var selected: Int?
    var body: some View {
        ZStack {
            Color(red:0.055,green:0.052,blue:0.08).ignoresSafeArea()
            if intro {
                RoosterOpening(visible: $intro)
            } else if connect.guestGate {
                ConnectGuestGateView()
            } else if account.profile > 0 {
                if account.needsSource {
                    NavigationStack { SourceSettings() }
                } else { Home() }
            }
            else {
                VStack(spacing:24) {
                    Image("Brand").resizable().scaledToFit().frame(height:135)
                    if account.profiles.isEmpty {
                        Text("Watch your library, anywhere").font(.title2)
                        TextField("Email",text:$email).textContentType(.emailAddress)
                        SecureField("Password",text:$password)
                        Button("Sign in") { account.run { defer { password = "" }; try await account.signIn(email,password) } }
                        Button("Continue without account") { account.run { password = ""; try await account.openGuest() } }
                    } else if let index = selected {
                        SecureField("Profile PIN",text:$pin)
                        Button("Continue") { account.run { defer { pin = "" }; try await account.select(account.profiles[index],pin:pin); selected = nil } }
                        Button("Back") { selected = nil; pin = "" }
                    } else {
                        Text("Who's watching?").font(.title)
                        ForEach(account.profiles.indices,id:\.self) { index in
                            let row = account.profiles[index]
                            Button {
                                if row["pinEnabled"] as? Bool == true { selected = index }
                                else { account.run { try await account.select(row,pin:"") } }
                            } label: {
                                HStack { Portrait(url:account.avatar(row)); Text(row.text("name")) }
                            }
                        }
                        Button("Sign out") { account.signOut() }
                    }
                }.frame(width:740)
            }
            if account.importing {
                Color.black.opacity(0.92).ignoresSafeArea()
                ProgressView("Loading IPTV channels…")
            } else if account.busy { ProgressView().padding().background(.black.opacity(0.75)) }
        }
        .disabled(account.busy || account.importing)
        .preferredColorScheme(.dark).tint(.orange)
        .overlay { ConnectApprovalOverlay() }
        .environmentObject(account)
        .environmentObject(connect)
        .task(id:intro) { if !intro { try? await account.checkUpdates(automatic:true) } }
        .task { connect.bind(account: account) }
        .onChange(of: account.authRevision) { _, _ in connect.accountChanged() }
        .onChange(of: scenePhase) { _, phase in connect.setForeground(phase == .active) }
        .alert("RoosterTV",isPresented:Binding(get:{!account.updateNotice.isEmpty},set:{ if !$0 { account.updateNotice = "" } })) { Button("OK") { account.updateNotice = "" } } message: { Text(account.updateNotice) }
        .fullScreenCover(isPresented:Binding(get:{!account.error.isEmpty},set:{ if !$0 { account.error = "" } })) {
            VStack {
                Recovery(emotion:account.error.contains("maintenance") ? "sleepy" : account.error.contains("Request") || account.error.contains("connection") ? "nervous" : "dizzy",message:account.error)
                Button("Back") { account.error = "" }
            }
        }
    }
}
@main struct RoosterTV: App {
    var body: some Scene { WindowGroup { Start() } }
}
