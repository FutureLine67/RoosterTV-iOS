import Foundation

@main struct GuideDisplayChecks {
    static func main() throws {
        let shared: [String:Any] = ["show_program_details":["t":"b","v":false,"future":"keep"],
            "show_program_details_p2":["t":"b","v":true],"show_program_details_all":["t":"b","v":true],
            "show_preview":["t":"b","v":false],"unknown":["nested":["value":42]],
            "guide_info_hidden":["t":"str","v":"title,future-part"]]
        let local: [String:Any] = ["show_preview":["t":"b","v":true],"show_program_details":["t":"b","v":true]]
        var policy=GuideDisplayPolicy()
        precondition(policy.slot(.info,profile:2) == "show_program_details")
        precondition(GuideDisplayPreferences.value(.info,profile:2,policy:policy,server:shared,local:local) == .flag(false))
        precondition(GuideDisplayPreferences.value(.preview,profile:2,policy:policy,server:shared,local:local) == .flag(true))
        precondition(GuideDisplayPreferences.value(.info,profile:2,policy:policy,server:shared,local:local,legacy:false) == .flag(true))
        let base=try GuideDisplayPreferences.patch(.info,value:.flag(true),profile:2,policy:policy,document:shared)
        precondition((base["show_program_details"] as! [String:Any])["future"] as? String == "keep")
        precondition(NSDictionary(dictionary:base["unknown"] as! [String:Any]).isEqual(to:shared["unknown"] as! [String:Any]))
        policy.setScope(all:false,field:.info,profile:2)
        precondition(policy.slot(.info,profile:2) == "show_program_details_p2")
        precondition(policy.slot(.info,profile:3) == "show_program_details")
        precondition(GuideDisplayPreferences.value(.info,profile:2,policy:policy,server:shared,local:local) == .flag(true))
        let privateChange=try GuideDisplayPreferences.patch(.info,value:.flag(false),profile:2,policy:policy,document:shared)
        precondition((privateChange["show_program_details_p2"] as! [String:Any])["v"] as? Bool == false)
        precondition(NSDictionary(dictionary:privateChange["show_program_details"] as! [String:Any]).isEqual(to:shared["show_program_details"] as! [String:Any]))
        policy.setScope(all:true,field:.info,profile:3)
        precondition(policy.slot(.info,profile:3) == "show_program_details_all")
        precondition(policy.slot(.info,profile:2) == "show_program_details_p2","Individual choice takes precedence over all-profiles")
        policy.setScope(all:true,field:.info,profile:2)
        precondition(policy.slot(.info,profile:2) == "show_program_details_all")
        policy.setSync(false,field:.info,profile:2)
        precondition(!policy.canSync(.info,profile:3))
        policy.setScope(all:false,field:.info,profile:4)
        precondition(!policy.canSync(.info,profile:4),"Changing scope retains effective sync choice")
        policy.setSync(true,field:.info,profile:4)
        precondition(policy.canSync(.info,profile:4) && !policy.canSync(.info,profile:2))
        let restored=GuideDisplayPolicy(data:try policy.encoded())
        precondition(restored.slot(.info,profile:4) == "show_program_details_p4" && restored.canSync(.info,profile:4))
        precondition(!restored.canSync(.preview,profile:4))
        let future=GuideDisplayPolicy(data:Data("{\"version\":1,\"all\":[\"live/clock_24h\",7],\"unknown\":{\"keep\":true}}".utf8))
        precondition(future.slot(.clock,profile:2) == "clock_24h_all")
        let encodedFuture=try JSONSerialization.jsonObject(with:future.encoded()) as! [String:Any]
        precondition(encodedFuture["unknown"] != nil)
        let invalid=GuideDisplayPolicy(data:Data("{\"version\":99,\"all\":[\"live/clock_24h\"]}".utf8))
        precondition(invalid.slot(.clock,profile:2) == "clock_24h")
        precondition(GuideDisplayField.info.decode(["v":1]) == .flag(true))
        precondition(GuideDisplayField.clock.decode(["v":1]) == .flag(false),"Numbers are not Boolean settings")
        precondition(GuideDisplayField.darkness.decode(["v":false]) == .text("darker"))
        precondition(GuideDisplayPreferences.toggledPart("title",hidden:"title,future-part") == "future-part")
        precondition(GuideDisplayPreferences.toggledPart("progress",hidden:"title,future-part") == "future-part,progress,title")
        precondition(GuideDarkness.surface("standard") == 0.50 && GuideDarkness.surface("darker") == 0.66 && GuideDarkness.surface("solid") == 0.94)
        precondition(GuideDarkness.raised("standard") == 0.58 && GuideDarkness.raised("darker") == 0.72 && GuideDarkness.raised("solid") == 0.96)
        precondition(GuideDarkness.info("standard") == 0.66 && GuideDarkness.info("darker") == 0.86 && GuideDarkness.info("solid") == 0.97)
        let midnight=ISO8601DateFormatter().date(from:"2026-12-20T00:05:00Z")!,zone=TimeZone(secondsFromGMT:0)!
        precondition(GuideDisplayClock.text(midnight,use24Hour:true,timeZone:zone) == "00:05")
        precondition(GuideDisplayClock.text(midnight,use24Hour:false,timeZone:zone) == "12:05 AM")
        do { _=try GuideDisplayPreferences.patch(.info,value:.text("wrong"),profile:2,policy:policy,document:shared);preconditionFailure("Invalid setting accepted") }
        catch GuideDisplayError.invalidValue { }
        print("Guide display checks passed: Android defaults, legacy/shared/profile slots, sync choices, policy roundtrip, unknown-field preservation, typed values and hidden parts.")
    }
}
