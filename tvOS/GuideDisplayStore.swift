import Foundation
import Combine

@MainActor final class GuideDisplayStore: ObservableObject {
    @Published private(set) var values: [GuideDisplayField:GuideDisplayValue] = [:]
    @Published private(set) var loaded=false
    @Published private(set) var busy=false
    @Published private(set) var warning=""
    private var policy=GuideDisplayPolicy()
    private var server: Row = [:], local: Row = [:]
    private var owner="", storage=""
    private var profile=1
    private var request=UUID()
    private let defaults: UserDefaults
    init(defaults: UserDefaults = .standard) { self.defaults=defaults }
    func belongs(to account: Account) -> Bool { owner == account.guideOwner }
    func value(_ field: GuideDisplayField) -> GuideDisplayValue { values[field] ?? field.initial }
    func flag(_ field: GuideDisplayField) -> Bool { if case .flag(let value)=value(field) { return value };return false }
    func text(_ field: GuideDisplayField) -> String { if case .text(let value)=value(field) { return value };return "" }
    func shows(_ part: String) -> Bool { !text(.hidden).split(separator:",").map { String($0).trimmingCharacters(in:.whitespacesAndNewlines) }.contains(part) }
    func allProfiles(_ field: GuideDisplayField) -> Bool { policy.allProfiles(field,profile:profile) }
    func syncs(_ field: GuideDisplayField) -> Bool { policy.canSync(field,profile:profile) }
    private func publish(guest: Bool) {
        values=Dictionary(uniqueKeysWithValues:GuideDisplayField.allCases.map {
            ($0,GuideDisplayPreferences.value($0,profile:profile,policy:policy,server:guest ? local : server,local:local))
        })
    }
    func load(account: Account) async {
        let token=UUID();request=token;owner=account.guideOwner;profile=max(1,account.profile)
        let expected=owner
        storage="guide-display-"+account.displayStorageOwner
        loaded=false;busy=false;warning="";server=[:];local=[:];values=[:]
        policy=GuideDisplayPolicy(data:defaults.data(forKey:storage+"-policy"))
        if let data=defaults.data(forKey:storage+"-values"),let decoded=(try? JSONSerialization.jsonObject(with:data)) as? Row { local=decoded }
        do {
            let result: Row
            if account.guest { result=[:] } else { result=try await account.setupForGuide() }
            try Task.checkCancellation()
            guard request == token,account.guideOwner == expected else { return }
            server=result["data"] as? Row ?? [:];publish(guest:account.guest);loaded=true
        } catch {
            if request == token,account.guideOwner == expected,!Task.isCancelled { warning="Guide display settings could not load. Try again." }
        }
    }
    func save(_ field: GuideDisplayField,value: GuideDisplayValue,account: Account) async {
        await apply(field,value:value,nextPolicy:policy,account:account)
    }
    func sharing(_ field: GuideDisplayField,all: Bool? = nil,sync: Bool? = nil,account: Account) async {
        var next=policy
        if let all { next.setScope(all:all,field:field,profile:profile) }
        if let sync { next.setSync(sync,field:field,profile:profile) }
        await apply(field,value:value(field),nextPolicy:next,account:account)
    }
    private func apply(_ field: GuideDisplayField,value: GuideDisplayValue,nextPolicy: GuideDisplayPolicy,account: Account) async {
        guard loaded,!busy,belongs(to:account) else { return }
        let expected=owner,token=request,id=profile,key=storage,guest=account.guest
        let previous=values
        func current() -> Bool { request == token && account.guideOwner == expected && !Task.isCancelled }
        busy=true;warning="";values[field]=value
        defer { if request == token { busy=false } }
        do {
            let updatedLocal=try GuideDisplayPreferences.patch(field,value:value,profile:id,policy:nextPolicy,document:local)
            var updatedServer=server
            if !guest,nextPolicy.canSync(field,profile:id) {
                for attempt in 0...1 {
                    guard current() else { throw CancellationError() }
                    let document=try await account.setupForGuide()
                    guard current() else { throw CancellationError() }
                    updatedServer=try GuideDisplayPreferences.patch(field,value:value,profile:id,policy:nextPolicy,document:document["data"] as? Row ?? [:])
                    do {
                        _=try await account.request(cloud+"/setup",["data":updatedServer,"baseRevision":document["revision"] ?? 0,"device":"tvOS"],method:"PUT")
                        guard current() else { throw CancellationError() }
                        break
                    } catch {
                        guard current() else { throw CancellationError() }
                        if attempt == 0,(error as? Failure)?.statusCode == 409 { continue }
                        throw error
                    }
                }
            }
            guard current() else { throw CancellationError() }
            let data=try JSONSerialization.data(withJSONObject:updatedLocal),rules=try nextPolicy.encoded()
            defaults.set(data,forKey:key+"-values");defaults.set(rules,forKey:key+"-policy")
            local=updatedLocal;server=updatedServer;policy=nextPolicy;publish(guest:guest)
        } catch {
            if current() { values=previous;warning="Guide display settings could not save. Try again." }
        }
    }
}
