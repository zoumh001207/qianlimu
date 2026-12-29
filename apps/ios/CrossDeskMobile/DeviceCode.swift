import Foundation

// 只接受九位设备码。格式化不会把端口、地址或过长的输入截成另一台设备的号码。
enum DeviceCode {
    static func compact(_ input: String) -> String {
        var digits: [UInt8] = []
        for scalar in input.unicodeScalars {
            switch scalar.value {
            case 9, 10, 13, 32, 0x3000: continue
            case 48...57: digits.append(UInt8(scalar.value))
            case 0xFF10...0xFF19: digits.append(UInt8(scalar.value - 0xFF10 + 48))
            default: return input
            }
            if digits.count > 9 { return input }
        }
        return String(decoding: digits, as: UTF8.self)
    }

    static func valid(_ value: String) -> Bool {
        value.utf8.count == 9 && value.utf8.allSatisfy { (48...57).contains($0) }
    }

    static func formatted(_ input: String) -> String {
        let value = compact(input)
        guard value.utf8.count <= 9, value.utf8.allSatisfy({ (48...57).contains($0) }) else { return input }
        let digits = Array(value)
        return stride(from: 0, to: digits.count, by: 3)
            .map { String(digits[$0..<min($0 + 3, digits.count)]) }
            .joined(separator: " ")
    }
}

// 只用于设备和记录列表。匹配结果不参与连接目标解析，也不读取访问凭据。
struct WorkspaceDeviceSearch {
    private struct Term {
        let label: String
        let digits: String
    }

    private let terms: [Term]

    private static func normalize(_ input: String) -> String {
        let value = input.precomposedStringWithCompatibilityMapping.lowercased()
        return String(value.map { "‐‑‒–—".contains($0) ? Character("-") : $0 })
    }

    private static func numberPart(_ word: String) -> Bool {
        word.utf8.allSatisfy { $0 == 45 || (48...57).contains($0) }
    }

    init(_ input: String) {
        let words = Self.normalize(input).split(whereSeparator: { $0.isWhitespace }).map { String($0) }
        var result: [Term] = []
        var i = 0
        while i < words.count {
            var label = words[i]
            i += 1
            if Self.numberPart(label) {
                // 连续的设备码片段合并查找，不能跳过中间的数字。
                while i < words.count && Self.numberPart(words[i]) {
                    label += words[i]
                    i += 1
                }
                result.append(Term(label: label, digits: label.filter { $0 != "-" }))
            } else {
                result.append(Term(label: label, digits: ""))
            }
        }
        terms = result
    }

    func matches(id: String, name: String, alias: String, platform: String, groups: [String]) -> Bool {
        if terms.isEmpty { return true }
        let source = [name, alias, id, platform == "unknown" ? "" : platform] + groups
        let labels = source.map { Self.normalize($0).filter { !$0.isWhitespace } }
        return terms.allSatisfy { term in
            if !term.digits.isEmpty && id.contains(term.digits) { return true }
            return labels.contains { $0.contains(term.label) }
        }
    }
}
