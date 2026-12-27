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
