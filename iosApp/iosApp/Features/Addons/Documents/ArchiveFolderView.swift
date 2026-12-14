import SwiftUI
import Shared

/// Una cartella di un archivio estratto, con il suo titolo.
///
/// L'elenco e l'ordine li da' `shared` (`DocumentFiles.list`); qui c'e' solo
/// la lista. Toccare una cartella entra, toccare un file lo apre nel visore dei
/// documenti: PDF con PDFKit, archivi annidati di nuovo a cartelle, il resto
/// con l'anteprima di sistema.
struct ArchiveFolderView: View {
    let directory: URL

    var body: some View {
        ArchiveFolderList(directory: directory, skipped: 0)
            .navigationTitle(directory.lastPathComponent)
            .navigationBarTitleDisplayMode(.inline)
    }
}

/// Il contenuto di una cartella. Lo usa anche `DocumentFileView` quando
/// l'archivio non ha un `main.pdf` e si esplora subito.
struct ArchiveFolderList: View {
    let directory: URL
    /// Voci dell'archivio che non si sono potute estrarre.
    let skipped: Int
    @State private var nodes: [ArchiveNode]?

    var body: some View {
        List {
            if let nodes {
                Section {
                    ForEach(nodes, id: \.path) { node in
                        row(node)
                    }
                } footer: {
                    if skipped > 0 {
                        Text(tr(
                            "addons.documents.archive_skipped",
                            fallback: "{count} file non si sono potuti aprire (protetti o danneggiati).",
                            ["count": String(skipped)]
                        ))
                    }
                }
            }
        }
        .listStyle(.insetGrouped)
        .overlay {
            if nodes == nil {
                ProgressView()
            } else if nodes?.isEmpty == true {
                ContentUnavailableView(
                    tr("addons.documents.folder_empty", fallback: "Cartella vuota"),
                    systemImage: "folder"
                )
            }
        }
        .task {
            guard nodes == nil else { return }
            let path = directory.path
            nodes = await Task.detached(priority: .userInitiated) {
                DocumentFiles.shared.list(directoryPath: path)
            }.value
        }
    }

    @ViewBuilder
    private func row(_ node: ArchiveNode) -> some View {
        let url = URL(fileURLWithPath: node.path, isDirectory: node.isDirectory)
        NavigationLink {
            if node.isDirectory {
                ArchiveFolderView(directory: url)
            } else {
                DocumentFileView(url: url)
            }
        } label: {
            Label {
                VStack(alignment: .leading, spacing: 2) {
                    Text(node.name)
                        .lineLimit(2)
                    Text(subtitle(node))
                        .font(.caption)
                        .foregroundStyle(.secondary)
                }
            } icon: {
                Image(systemName: symbol(for: node.kind))
                    .foregroundStyle(node.isDirectory ? AppTheme.Colors.brandTintAdaptive : .secondary)
            }
        }
        .contextMenu {
            if !node.isDirectory {
                ShareLink(item: url) {
                    Label(tr("common.share", fallback: "Condividi"), systemImage: "square.and.arrow.up")
                }
            }
        }
        .swipeActions(edge: .trailing, allowsFullSwipe: false) {
            if !node.isDirectory {
                ShareLink(item: url) {
                    Label(tr("common.share", fallback: "Condividi"), systemImage: "square.and.arrow.up")
                }
                .tint(AppTheme.Colors.brandPrimary)
            }
        }
    }

    private func subtitle(_ node: ArchiveNode) -> String {
        if node.isDirectory {
            return tr("addons.documents.folder_items", fallback: "{count} elementi", ["count": String(node.size)])
        }
        // "1,2 MB" / "1.2 MB": separatore decimale della lingua dell'app.
        return node.size.formatted(.byteCount(style: .file).locale(AppLocale.current))
    }

    private func symbol(for kind: ArchiveNodeKind) -> String {
        switch kind {
        case .folder: return "folder.fill"
        case .pdf: return "doc.richtext.fill"
        case .image: return "photo.fill"
        case .text: return "doc.plaintext.fill"
        case .word: return "doc.text.fill"
        case .spreadsheet: return "tablecells.fill"
        case .presentation: return "rectangle.on.rectangle.angled.fill"
        case .archive: return "doc.zipper"
        case .email: return "envelope.fill"
        case .audio: return "waveform"
        case .video: return "play.rectangle.fill"
        default: return "doc.fill"
        }
    }
}
