import SwiftUI
import ImageIO

/// Un'immagine da leggere: si apre intera nello schermo e si puo' ingrandire
/// ma anche rimpicciolire sotto quella misura.
///
/// L'anteprima di sistema (QuickLook) la blocca alla larghezza dello schermo:
/// una scansione o un PNG piccolo finivano ingranditi da bordo a bordo, sgranati
/// e scomodi, senza modo di tornare indietro. Qui la scala parte da "tutta
/// l'immagine visibile" e scende fino a un quarto, sale fino a dieci volte;
/// il doppio tocco alterna tra intera e ingrandita nel punto toccato.
struct ZoomableImageView: View {
    let url: URL
    @State private var image: UIImage?
    @State private var failed = false

    var body: some View {
        ZStack {
            if let image {
                ZoomableImageScroll(image: image)
            } else if failed {
                ContentUnavailableView(
                    tr("addons.documents.image_error", fallback: "Impossibile aprire l'immagine"),
                    systemImage: "photo"
                )
            } else {
                ProgressView()
            }
        }
        .task {
            guard image == nil else { return }
            let file = url
            let loaded = await Task.detached(priority: .userInitiated) { Self.load(file) }.value
            image = loaded
            failed = loaded == nil
        }
    }

    /// Decodifica gia' ridotta a 4096 px sul lato lungo: una foto da 48 MP
    /// aperta a piena risoluzione occuperebbe quasi 200 MB di memoria.
    /// L'orientamento EXIF lo applica ImageIO.
    private nonisolated static func load(_ url: URL) -> UIImage? {
        guard let source = CGImageSourceCreateWithURL(url as CFURL, nil) else { return nil }
        let options: [CFString: Any] = [
            kCGImageSourceCreateThumbnailFromImageAlways: true,
            kCGImageSourceCreateThumbnailWithTransform: true,
            kCGImageSourceThumbnailMaxPixelSize: 4096,
        ]
        guard let cg = CGImageSourceCreateThumbnailAtIndex(source, 0, options as CFDictionary) else { return nil }
        return UIImage(cgImage: cg)
    }
}

private struct ZoomableImageScroll: UIViewRepresentable {
    let image: UIImage

    func makeUIView(context: Context) -> ImageScrollView { ImageScrollView(image: image) }

    func updateUIView(_ view: ImageScrollView, context: Context) {
        if view.imageView.image !== image { view.setImage(image) }
    }
}

/// `UIScrollView` con lo zoom di sistema: il pizzico e l'inerzia sono quelli
/// di Foto. Qui si decidono solo i limiti, la centratura e il doppio tocco.
final class ImageScrollView: UIScrollView, UIScrollViewDelegate {
    let imageView = UIImageView()
    private var lastSize: CGSize = .zero
    /// Finche' l'utente non zooma, a ogni rotazione l'immagine torna intera.
    private var userZoomed = false

    init(image: UIImage) {
        super.init(frame: .zero)
        delegate = self
        showsHorizontalScrollIndicator = false
        showsVerticalScrollIndicator = false
        bouncesZoom = true
        decelerationRate = .fast
        contentInsetAdjustmentBehavior = .never
        backgroundColor = .systemBackground
        imageView.contentMode = .scaleToFill
        addSubview(imageView)

        let doubleTap = UITapGestureRecognizer(target: self, action: #selector(handleDoubleTap(_:)))
        doubleTap.numberOfTapsRequired = 2
        addGestureRecognizer(doubleTap)

        setImage(image)
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) { fatalError("init(coder:) non usato") }

    func setImage(_ image: UIImage) {
        zoomScale = 1
        imageView.image = image
        imageView.frame = CGRect(origin: .zero, size: image.size)
        contentSize = image.size
        userZoomed = false
        lastSize = .zero
        setNeedsLayout()
    }

    /// La scala a cui l'immagine sta tutta nello schermo, in larghezza e in altezza.
    private var fitScale: CGFloat {
        guard let size = imageView.image?.size, size.width > 0, size.height > 0,
              bounds.width > 0, bounds.height > 0 else { return 1 }
        return min(bounds.width / size.width, bounds.height / size.height)
    }

    override func layoutSubviews() {
        super.layoutSubviews()
        guard bounds.size != lastSize, bounds.width > 0, bounds.height > 0 else { return }
        lastSize = bounds.size
        let fit = fitScale
        // Prima i limiti, poi la scala: con il minimo ancora a 1, una scala
        // piu' piccola verrebbe riportata a 1 e l'immagine partirebbe enorme.
        minimumZoomScale = fit * 0.25
        maximumZoomScale = max(fit * 10, 4)
        zoomScale = userZoomed ? min(max(zoomScale, minimumZoomScale), maximumZoomScale) : fit
        centerContent()
    }

    func viewForZooming(in scrollView: UIScrollView) -> UIView? { imageView }

    func scrollViewWillBeginZooming(_ scrollView: UIScrollView, with view: UIView?) {
        userZoomed = true
    }

    func scrollViewDidZoom(_ scrollView: UIScrollView) { centerContent() }

    /// Quando l'immagine e' piu' piccola dello schermo resta al centro, non
    /// incollata in alto a sinistra.
    private func centerContent() {
        let x = max((bounds.width - contentSize.width) / 2, 0)
        let y = max((bounds.height - contentSize.height) / 2, 0)
        contentInset = UIEdgeInsets(top: y, left: x, bottom: y, right: x)
    }

    @objc private func handleDoubleTap(_ gesture: UITapGestureRecognizer) {
        let fit = fitScale
        guard let size = imageView.image?.size, size.width > 0 else { return }
        if abs(zoomScale - fit) > fit * 0.05 {
            userZoomed = false
            setZoomScale(fit, animated: true)
            return
        }
        // Ingrandita nel punto toccato: almeno a tutta larghezza, che per una
        // pagina scansionata e' la misura per leggere una riga.
        let target = min(maximumZoomScale, max(fit * 2.5, bounds.width / size.width))
        let point = gesture.location(in: imageView)
        let width = bounds.width / target
        let height = bounds.height / target
        userZoomed = true
        zoom(to: CGRect(x: point.x - width / 2, y: point.y - height / 2, width: width, height: height), animated: true)
    }
}
