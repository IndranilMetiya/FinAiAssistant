import SwiftUI

extension Color {
    init(_ hex: UInt32) {
        self.init(red: Double(hex >> 16 & 0xFF) / 255, green: Double(hex >> 8 & 0xFF) / 255, blue: Double(hex & 0xFF) / 255)
    }
    // The website's colours.
    static let brand = Color(0x087C65), deepGreen = Color(0x0D3D32), paleGreen = Color(0xE7F3EE), page = Color(0xF5F7F6)
    static let ink = Color(0x202B27), muted = Color(0x5F6E66), line = Color(0xE4EAE6), danger = Color(0xA84534), good = Color(0x087953)
}

struct Logo: View {
    var light = false
    var body: some View {
        HStack(spacing: 9) {
            Image(systemName: "waveform.path.ecg").font(.system(size: 17, weight: .bold)).foregroundStyle(.white)
                .frame(width: 32, height: 32).background(light ? Color(0x2A9579) : .brand, in: .rect(cornerRadius: 10))
            (Text("fin").foregroundStyle(light ? .white : Color(0x22332B)) + Text("pilot.").foregroundStyle(light ? .white : Color.brand))
                .font(.system(size: 24, weight: .bold)).tracking(-1.2)
        }
        .accessibilityElement(children: .ignore).accessibilityLabel("FinPilot")
    }
}

struct Panel<Content: View>: View {
    @ViewBuilder var content: Content
    var body: some View {
        VStack(alignment: .leading, spacing: 10) { content }
            .frame(maxWidth: .infinity, alignment: .leading).padding(16)
            .background(.white, in: .rect(cornerRadius: 16))
            .overlay(RoundedRectangle(cornerRadius: 16).stroke(Color.line))
    }
}

struct Heading: View {
    let text: String
    var detail: String?
    init(_ text: String, _ detail: String? = nil) { self.text = text; self.detail = detail }
    var body: some View {
        VStack(alignment: .leading, spacing: 2) {
            Text(text).font(.headline).accessibilityAddTraits(.isHeader)
            if let detail { Text(detail).font(.footnote).foregroundStyle(Color.muted) }
        }
    }
}

struct PageTitle: View {
    let over, title, detail: String
    var body: some View {
        VStack(alignment: .leading, spacing: 3) {
            Text(over.uppercased()).font(.caption2.bold()).tracking(1).foregroundStyle(Color.brand)
            Text(title).font(.title.bold()).tracking(-0.6).accessibilityAddTraits(.isHeader)
            Text(detail).font(.subheadline).foregroundStyle(Color.muted)
        }
    }
}

struct IconTile: View {
    let icon: String
    var background = Color(0xEDF2EF)
    var tint = Color(0x547264)
    var size: CGFloat = 32
    var body: some View {
        Image(systemName: icon).font(.system(size: size * 0.46, weight: .semibold)).foregroundStyle(tint)
            .frame(width: size, height: size).background(background, in: .rect(cornerRadius: 9)).accessibilityHidden(true)
    }
}

struct Metric: View {
    enum Tone { case normal, good, bad }
    let label, value, detail, icon: String
    var tone = Tone.normal
    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            HStack {
                Text(label).font(.footnote.weight(.medium)).foregroundStyle(Color.muted)
                Spacer(minLength: 4)
                IconTile(icon: icon, background: tone == .good ? Color(0xE4F4EC) : tone == .bad ? Color(0xFBECE8) : Color(0xEDF2EF),
                         tint: tone == .good ? .good : tone == .bad ? .danger : Color(0x547264))
            }
            Text(value).font(.title2.bold()).tracking(-0.5).lineLimit(1).minimumScaleFactor(0.6)
                .foregroundStyle(tone == .good ? Color.good : tone == .bad ? .danger : .ink)
            Text(detail).font(.caption2).foregroundStyle(Color.muted)
            Spacer(minLength: 0)
        }
        .padding(14).frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
        .background(.white, in: .rect(cornerRadius: 16)).overlay(RoundedRectangle(cornerRadius: 16).stroke(Color.line))
        .accessibilityElement(children: .combine)
    }
}

/// Two cards in a row, all equally tall.
struct Cards: View {
    let cards: [Metric]
    var body: some View {
        Grid(horizontalSpacing: 10, verticalSpacing: 10) {
            ForEach(Array(stride(from: 0, to: cards.count, by: 2)), id: \.self) { index in
                GridRow {
                    cards[index].gridCellColumns(index + 1 < cards.count ? 1 : 2)
                    if index + 1 < cards.count { cards[index + 1] }
                }
            }
        }
    }
}

struct Avatar: View {
    let name: String
    var size: CGFloat = 36
    var body: some View {
        Text(name.trimmingCharacters(in: .whitespaces).prefix(1).uppercased().isEmpty ? "F" : name.trimmingCharacters(in: .whitespaces).prefix(1).uppercased())
            .font(.system(size: size * 0.42, weight: .bold)).foregroundStyle(Color(0x09644F))
            .frame(width: size, height: size).background(Color(0xDFF0E9), in: .circle).accessibilityHidden(true)
    }
}

struct PaymentText: View {
    let row: Payment
    var body: some View {
        HStack(spacing: 12) {
            IconTile(icon: row.credit ? "arrow.down.left" : "arrow.up.right", background: Color(row.credit ? 0xE6F4EB : 0xEEF1EF), tint: Color(row.credit ? 0x18805B : 0x62776C), size: 38)
            VStack(alignment: .leading, spacing: 3) {
                Text(row.merchant).fontWeight(.semibold).lineLimit(2)
                Text(dateLabel(row.transactionDate, time: !row.dateOnly)).font(.footnote).foregroundStyle(Color.muted)
                Text(human(row.group)).font(.caption2.weight(.medium)).lineLimit(1).foregroundStyle(Color(0x55665B))
                    .padding(.horizontal, 8).padding(.vertical, 3).background(Color(0xF1F5F2), in: .rect(cornerRadius: 6))
            }
            Spacer(minLength: 8)
            Text((row.credit ? "+" : "−") + money(row.amount)).fontWeight(.bold).foregroundStyle(row.credit ? Color.good : .ink).fixedSize()
        }
        .multilineTextAlignment(.leading).accessibilityElement(children: .combine)
    }
}

struct EmptyNote: View {
    let icon, title, text: String
    var body: some View {
        VStack(spacing: 6) {
            IconTile(icon: icon, background: .paleGreen, tint: .brand, size: 52).padding(.bottom, 6)
            Text(title).fontWeight(.semibold)
            Text(text).font(.footnote).foregroundStyle(Color.muted)
        }
        .multilineTextAlignment(.center).frame(maxWidth: .infinity).padding(.vertical, 24)
    }
}

struct Loading: View {
    var body: some View { ProgressView().controlSize(.large).frame(maxWidth: .infinity).padding(36) }
}

struct Notice: View {
    let title: String
    var detail: String?
    let action, icon: String
    let run: () -> Void
    var body: some View {
        HStack(spacing: 12) {
            IconTile(icon: icon, background: Color(0xDEEFE6), tint: .brand, size: 36)
            VStack(alignment: .leading) {
                Text(title).font(.subheadline.weight(.semibold))
                if let detail { Text(detail).font(.footnote).foregroundStyle(Color.muted) }
            }
            Spacer(minLength: 4)
            Button(action, action: run).fontWeight(.bold)
        }
        .padding(12).background(Color(0xF0F8F4), in: .rect(cornerRadius: 14)).overlay(RoundedRectangle(cornerRadius: 14).stroke(Color(0xD4EADC)))
    }
}

/// The website's filled and outlined buttons.
struct Filled: ButtonStyle {
    var color = Color.brand
    var wide = false
    @Environment(\.isEnabled) private var enabled
    func makeBody(configuration: Configuration) -> some View {
        configuration.label.font(.subheadline.weight(.semibold)).foregroundStyle(.white)
            .padding(.horizontal, 16).frame(maxWidth: wide ? .infinity : nil, minHeight: 44)
            .background(color.opacity(enabled ? configuration.isPressed ? 0.8 : 1 : 0.5), in: .rect(cornerRadius: 11)).contentShape(.rect)
    }
}
struct Outlined: ButtonStyle {
    var wide = false
    @Environment(\.isEnabled) private var enabled
    func makeBody(configuration: Configuration) -> some View {
        configuration.label.font(.subheadline.weight(.semibold)).foregroundStyle(Color(0x34483D).opacity(enabled ? 1 : 0.5))
            .padding(.horizontal, 14).frame(maxWidth: wide ? .infinity : nil, minHeight: 44)
            .background(configuration.isPressed ? Color(0xF0F5F2) : .white, in: .rect(cornerRadius: 11))
            .overlay(RoundedRectangle(cornerRadius: 11).stroke(Color(0xDCE5DF))).contentShape(.rect)
    }
}
struct Chip: View {
    let label: String
    let selected: Bool
    let pick: () -> Void
    var body: some View {
        Button(action: pick) {
            Text(label).font(.subheadline.weight(selected ? .semibold : .regular)).foregroundStyle(selected ? Color(0x08634F) : .ink)
                .padding(.horizontal, 14).frame(minHeight: 38)
                .background(selected ? Color.paleGreen : .white, in: .rect(cornerRadius: 10))
                .overlay(RoundedRectangle(cornerRadius: 10).stroke(selected ? Color.brand : Color(0xDCE5DF)))
        }
        .buttonStyle(.plain).accessibilityAddTraits(selected ? .isSelected : [])
    }
}
extension View {
    func field() -> some View {
        padding(.horizontal, 12).frame(minHeight: 46).background(.white, in: .rect(cornerRadius: 11)).overlay(RoundedRectangle(cornerRadius: 11).stroke(Color(0xDCE5DF)))
    }
}
