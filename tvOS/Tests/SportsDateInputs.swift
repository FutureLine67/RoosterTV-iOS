import Foundation

@main struct SportsDateInputChecks {
    static func main() {
        let expected=1797616800.0
        for value in ["2026-12-18T18:00Z","2026-12-18T18:00:00Z","2026-12-18T12:00-06:00","2026-12-18T12:00:00-06:00"] {
            precondition(SportsEventDate.parse(value)?.timeIntervalSince1970 == expected,value)
        }
        let fractional=SportsEventDate.parse("2026-12-18T18:00:00.123Z")!
        precondition(abs(fractional.timeIntervalSince1970-expected-0.123)<0.00001)
        precondition(SportsEventDate.parse("") == nil)
        precondition(SportsEventDate.parse("not a schedule date") == nil)
        print("Sports timestamp minute/second/fraction/offset inputs passed")
    }
}
