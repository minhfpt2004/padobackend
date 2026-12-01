package com.oneforall.padobackend.seed;

import java.util.List;
import java.util.Map;

import static java.util.function.Function.identity;
import static java.util.stream.Collectors.toUnmodifiableMap;

public final class SeedProductPhotos {
    private static final String LINH = "seller.linh@pado.test";
    private static final String MINH = "seller.minh@pado.test";

    static final List<MvpListing> MVP_LISTINGS = List.of(
            mvp(LINH, "Áo khoác denim vintage", "1542291026-7eec264c27ff", "denim-jacket"),
            mvp(LINH, "Áo sơ mi linen tối giản", "1598033129183-c4f50c736f10", "linen"),
            mvp(LINH, "Túi đeo chéo da nâu", "1553062407-98eeb64c6a62", "brown-crossbody"),
            mvp(LINH, "Mũ bucket local brand", "1521369909029-2afed882baee", "bucket"),
            mvp(MINH, "Đầm hoa midi mùa hè", "1595777457583-95e059d581b8", "floral"),
            mvp(MINH, "Giày sneaker trắng basic", "1549298916-b41d501d3772", "white-sneakers"),
            mvp(MINH, "Quần jeans ống rộng", "1542272604-787c3835535d", "wide-jeans"),
            mvp(MINH, "Áo thun graphic unisex", "1521572163474-6864f9cf17ab", "graphic-tee"),
            mvp(LINH, "Áo len cổ lọ màu be", "1434389677669-e08b4cac3105", "turtleneck"),
            mvp(LINH, "Quần kaki ống suông công sở", "1594633312681-425c7b97ccd1", "chinos"),
            mvp(LINH, "Váy tennis xếp ly trắng", "1583496661160-fb5886a0aaaa", "tennis"),
            mvp(LINH, "Giày loafer da đen", "1543163521-1bf539c55dd2", "loafers"),
            mvp(LINH, "Túi tote canvas tối giản", "1584917865442-de89df76afd3", "tote"),
            mvp(LINH, "Áo blazer oversized màu kem", "1591047139829-d91aecb6caea", "blazer"),
            mvp(MINH, "Áo polo navy thêu logo", "1627225924765-552d49cf47ad", "polo"),
            mvp(MINH, "Quần short denim xanh nhạt", "1591195853828-11db59a44f6b", "shorts"),
            mvp(MINH, "Váy lụa hai dây dự tiệc", "1566174053879-31528523f8ae", "red-dress"),
            mvp(MINH, "Áo hoodie zip màu xám", "1556821840-3a63f95609a7", "hoodie"),
            mvp(MINH, "Giày chạy bộ Nike đỏ", "1542291026-7eec264c27ff", "red-sneakers"),
            mvp(MINH, "Kính mát gọng nâu cổ điển", "1511499767150-a48a237f0083", "sunglasses"));

    private static final Map<String, MvpListing> MVP_BY_TITLE = MVP_LISTINGS.stream()
            .collect(toUnmodifiableMap(MvpListing::title, identity()));

    private SeedProductPhotos() {}

    public static List<String> forMvpListing(String title) {
        return MVP_BY_TITLE.get(title).gallery().images();
    }

    static boolean usedByMvp(Gallery gallery) {
        return MVP_LISTINGS.stream().anyMatch(listing -> listing.gallery().slug().equals(gallery.slug()));
    }

    private static MvpListing mvp(String owner, String title, String legacyPhotoId, String gallery) {
        return new MvpListing(owner, title, new Gallery(legacyPhotoId, gallery));
    }

    record MvpListing(String owner, String title, Gallery gallery) {}

    record Gallery(String legacyPhotoId, String slug) {
        Gallery variant(int number) {
            return number == 1 ? this : new Gallery(legacyPhotoId, slug + "-" + number);
        }

        String legacyCover() {
            return "https://images.unsplash.com/photo-" + legacyPhotoId + "?w=900";
        }

        List<String> images() {
            String base = "/seed-images/" + slug + "/";
            return List.of(base + "front.jpg", base + "back.jpg", base + "detail.jpg");
        }
    }
}
