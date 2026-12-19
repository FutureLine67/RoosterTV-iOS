import Foundation

enum SportsEventDate {
    static func parse(_ input: String, formatter: ISO8601DateFormatter = ISO8601DateFormatter()) -> Date? {
        // Team schedules omit seconds; scoreboards can include fractions.
        // Foundation's default Internet-date formatter accepts neither form.
        let value=input.replacingOccurrences(
            of:"^([0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2})(Z|[+-][0-9]{2}:[0-9]{2})$",
            with:"$1:00$2",options:.regularExpression)
        if let date=formatter.date(from:value) { return date }
        let fractional=ISO8601DateFormatter()
        fractional.formatOptions=[.withInternetDateTime,.withFractionalSeconds]
        return fractional.date(from:value)
    }
}
