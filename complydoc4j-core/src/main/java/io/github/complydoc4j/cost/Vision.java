package io.github.complydoc4j.cost;

/** Image tokens for one page at one resolution, under one provider's formula. */
final class Vision {

    private Vision() {}

    static int tokens(Estimator.Size size, Pricing.Formula formula) {
        return switch (formula.kind()) {
            case "width_height" -> widthHeight(size, formula);
            case "tiled" -> tiled(size, formula);
            case "flat_per_image" -> flat(size, formula);
            default -> throw new IllegalArgumentException("no handler for vision formula kind " + formula.kind());
        };
    }

    private static int widthHeight(Estimator.Size size, Pricing.Formula f) {
        if (size.widthPx() <= 0 || size.heightPx() <= 0 || f.divisor() <= 0) {
            return 0;
        }
        double tokens = ((double) size.widthPx() * size.heightPx()) / f.divisor();
        if (f.capTokens() != null) {
            tokens = Math.min(tokens, (double) f.capTokens());
        }
        return (int) Math.rint(tokens);
    }

    private static int tiled(Estimator.Size size, Pricing.Formula f) {
        if (size.widthPx() <= 0 || size.heightPx() <= 0 || f.tilePx() <= 0) {
            return 0;
        }
        int width = size.widthPx();
        int height = size.heightPx();
        int longSide = Math.max(width, height);
        int shortSide = Math.min(width, height);
        double scale = Math.min(1.0, Math.min((double) f.maxLongSidePx() / longSide,
                (double) f.maxShortSidePx() / shortSide));
        width = Math.max(1, (int) Math.rint(width * scale));
        height = Math.max(1, (int) Math.rint(height * scale));
        int tiles = ceil(width, f.tilePx()) * ceil(height, f.tilePx());
        return f.baseTokens() + tiles * f.tileTokens();
    }

    private static int flat(Estimator.Size size, Pricing.Formula f) {
        if (size.widthPx() <= 0 || size.heightPx() <= 0) {
            return 0;
        }
        Integer threshold = f.tileAbovePx();
        if (threshold == null || (size.widthPx() <= threshold && size.heightPx() <= threshold)) {
            return f.tokensPerImage();
        }
        int tiles = ceil(size.widthPx(), threshold) * ceil(size.heightPx(), threshold);
        return tiles * (f.tileTokens() != 0 ? f.tileTokens() : f.tokensPerImage());
    }

    private static int ceil(int a, int b) {
        return (a + b - 1) / b;
    }
}
