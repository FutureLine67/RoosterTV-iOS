import Foundation

typealias Row = [String:Any]
let cloud="https://example.test"
struct Failure: Error { let statusCode: Int }
@MainActor final class Account {
    var guest=false,profile=2,generation=UUID(),displayStorageOwner="account-A"
    var guideOwner: String { generation.uuidString+":"+String(profile) }
    var document: Row = ["show_program_details":["t":"b","v":true],"clock_24h":["t":"b","v":false],"unknown":["keep":7]]
    var revision=1,puts=0,reads=0
    var conflict=false,fail=false
    var onRead: (() -> Void)?
    func setupForGuide() async throws -> Row {
        reads += 1;onRead?();await Task.yield()
        return ["data":document,"revision":revision]
    }
    func request(_ path: String,_ body: Row? = nil,method: String? = nil) async throws -> Any {
        precondition(method == "PUT" && path == cloud+"/setup")
        puts += 1
        if conflict { conflict=false;revision += 1;document["concurrent"]="keep";throw Failure(statusCode:409) }
        if fail { throw Failure(statusCode:500) }
        precondition(body?["baseRevision"] as? Int == revision)
        document=body?["data"] as! Row;revision += 1;return Row()
    }
}

@main struct GuideDisplayStoreChecks {
    @MainActor static func main() async throws {
        let suite="GuideDisplayChecks-"+UUID().uuidString,defaults=UserDefaults(suiteName:suite)!
        defer { defaults.removePersistentDomain(forName:suite) }
        let account=Account(),store=GuideDisplayStore(defaults:defaults)
        await store.load(account:account)
        precondition(store.loaded && store.belongs(to:account) && !store.flag(.clock))
        account.conflict=true
        await store.save(.clock,value:.flag(true),account:account)
        precondition(store.flag(.clock) && account.puts == 2 && store.warning.isEmpty)
        precondition(account.document["concurrent"] as? String == "keep")
        precondition((account.document["unknown"] as! Row)["keep"] as? Int == 7)
        await store.save(.preview,value:.flag(false),account:account)
        precondition(!store.flag(.preview) && account.puts == 2,"Local preview must not upload by default")
        let restored=GuideDisplayStore(defaults:defaults);await restored.load(account:account)
        precondition(!restored.flag(.preview))
        let other=Account();other.displayStorageOwner="account-B"
        let separate=GuideDisplayStore(defaults:defaults);await separate.load(account:other)
        precondition(separate.flag(.preview),"Another account must not inherit local settings")
        await store.sharing(.info,all:false,account:account)
        await store.save(.info,value:.flag(false),account:account)
        precondition((account.document["show_program_details_p2"] as! Row)["v"] as? Bool == false)
        precondition((account.document["show_program_details"] as! Row)["v"] as? Bool == true)
        account.fail=true
        await store.save(.clock,value:.flag(false),account:account)
        precondition(store.flag(.clock) && !store.warning.isEmpty,"Failed save must roll back the visible value")
        account.fail=false
        let before=account.puts
        account.onRead={ account.generation=UUID() }
        await store.save(.clock,value:.flag(false),account:account)
        precondition(account.puts == before && !store.belongs(to:account),"Old-owner read must never proceed to a write")
        account.onRead=nil
        let stale=GuideDisplayStore(defaults:defaults)
        account.onRead={ account.profile=3 }
        await stale.load(account:account)
        precondition(!stale.loaded && !stale.belongs(to:account))
        let guest=Account();guest.guest=true;guest.displayStorageOwner="guest"
        let guestStore=GuideDisplayStore(defaults:defaults);await guestStore.load(account:guest)
        await guestStore.save(.clock,value:.flag(true),account:guest)
        precondition(guest.reads == 0 && guest.puts == 0 && guestStore.flag(.clock))
        print("Guide display store checks passed: conflict merge, local preview, account isolation, private profile slot, failed-save rollback, stale owner cancellation and guest persistence.")
    }
}
