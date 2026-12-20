import Foundation

typealias Row = [String:Any]
let cloud = "https://fixture.invalid"
struct Failure: LocalizedError {
    let errorDescription: String?
    let statusCode: Int?
    init(_ message: String,statusCode: Int? = nil) { errorDescription=message;self.statusCode=statusCode }
}
struct Channel { let calendarKey:String }

@MainActor final class Account {
    var generation=UUID(),profile=2,guest=false
    var guideFavorites:[String]=[],guideRecents:[String]=[]
    var guideSaving=false,guideLoaded=false,guidePreferenceOwner=""
    var guideHistoryWork:Task<Void,Error>?
    var data:Row=[:],revision=7,reads=0,writes=0,conflicts=0
    var changeOwnerOnRead=false
    func request(_ path:String,_ body:Row? = nil,method:String? = nil,emptyOnNotFound:Bool = false) async throws -> Any {
        if method == "PUT" {
            writes += 1
            precondition(body?["baseRevision"] as? Int == revision)
            if conflicts > 0 {
                conflicts -= 1;revision += 1
                data["concurrent"]=["t":"str","v":"preserve remote edit"]
                data["recent_p2"]=["t":"str","v":"[\"remote-new\",\"remote\"]"]
                throw Failure("Conflict",statusCode:409)
            }
            data=body?["data"] as? Row ?? [:];revision += 1
        } else {
            reads += 1
            if changeOwnerOnRead { generation=UUID() }
        }
        return ["data":data,"revision":revision] as Row
    }
}

@main struct GuideHistoryChecks {
    @MainActor static func main() async throws {
        let session=UUID()
        func stamp(_ key:String,adult:Bool = false) -> LivePlaybackHistory {
            LivePlaybackHistory(key:key,profile:2,session:session,addToRecent:!adult)
        }
        var data:Row=["recent":["t":"str","v":"[\"other-profile\"]"],
                      "recent_p2":["t":"str","v":"[\"remote\"]"],
                      "last_channel_p2":["t":"str","v":"remote"],
                      "Unknown":["t":"str","v":"preserve case"],
                      "unknown":["t":"str","v":"preserve separate field"]]
        let changed=try GuideHistory.updated(data,playback:stamp("source|guide|News#2\ncopy:Sports"))
        let changedRecent=try GuideHistory.recent(changed,profile:2)
        precondition(changedRecent == ["source|guide|News#2","remote"])
        precondition(GuideHistory.value(changed,"previous_channel",profile:2) as? String == "remote")
        precondition(GuideHistory.value(changed,"recent",profile:1) as? String == "[\"other-profile\"]")
        precondition((changed["Unknown"] as? Row)?["v"] as? String == "preserve case")
        precondition((changed["unknown"] as? Row)?["v"] as? String == "preserve separate field")
        for index in 0..<35 { data=try GuideHistory.updated(data,playback:stamp("channel\(index)")) }
        let newest=try GuideHistory.recent(data,profile:2)
        precondition(newest.count == 30 && newest.first == "channel34" && newest.last == "channel5")
        let adult=try GuideHistory.updated(data,playback:stamp("adult",adult:true))
        let adultRecent=try GuideHistory.recent(adult,profile:2)
        precondition(adultRecent == newest)
        precondition(GuideHistory.value(adult,"last_channel",profile:2) as? String == "adult")
        precondition(!GuideHistory.includesInRecent(name:"News",group:"Adult"))
        precondition(GuideHistory.includesInRecent(name:"News",group:"Local"))
        do { _=try GuideHistory.updated(["recent_p2":["t":"str","v":"broken"]],playback:stamp("key"));fatalError("Malformed preferences overwritten") }
        catch { }

        let account=Account();account.generation=session
        account.data=["recent_p2":["t":"str","v":"[\"remote\"]"],"last_channel_p2":["t":"str","v":"remote"],"recent":["t":"str","v":"[\"other-profile\"]"]]
        account.guidePreferenceOwner=account.guideOwner;account.guideRecents=["stale"]
        try await account.loadGuidePreferences()
        precondition(account.guideRecents == ["remote"])
        account.conflicts=1
        try await account.saveGuideHistory(stamp("watched"))
        precondition(account.writes == 2 && account.guideRecents == ["watched","remote-new","remote"])
        precondition((account.data["concurrent"] as? Row)?["v"] as? String == "preserve remote edit")
        precondition(GuideHistory.value(account.data,"recent",profile:1) as? String == "[\"other-profile\"]")
        let before=account.writes;account.changeOwnerOnRead=true
        do { try await account.saveGuideHistory(stamp("stale"));fatalError("Stale owner saved") }
        catch is CancellationError { }
        precondition(account.writes == before)

        let exhausted=Account();exhausted.generation=session;exhausted.conflicts=3
        do { try await exhausted.saveGuideHistory(stamp("conflict"));fatalError("Unbounded conflict retry") }
        catch let error as Failure { precondition(error.statusCode == 409) }
        precondition(exhausted.writes == 2)
        print("tvOS history: private slots, original identities, 30 recents, adult privacy, remote refresh, conflict merge and owner guards passed")
    }
}
