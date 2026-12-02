package com.oneforall.padobackend.seed;

import com.oneforall.padobackend.dto.ProductRequest;
import com.oneforall.padobackend.entity.DeliveryType;
import com.oneforall.padobackend.entity.OrderStatus;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

final class MarketplaceSeedFixture {
    static final String BATCH_ID = "marketplace-2026-12-v1";
    static final String ORDER_KEY_PREFIX = "SEED:" + BATCH_ID + ":ORDER:";
    static final String BOOST_KEY_PREFIX = "SEED:" + BATCH_ID + ":BOOST:";

    private static final List<Market> MARKETS = List.of(
            new Market("TP. Hồ Chí Minh", "TP. Hồ Chí Minh", "Quận 1", 10.7756, 106.7019,
                    "Cổng công viên Tao Đàn", "Sảnh văn phòng đường Nguyễn Du"),
            new Market("Hà Nội", "TP. Hồ Chí Minh", "Quận 3", 10.7869, 106.6852,
                    "Cổng Hồ Con Rùa", "Sảnh văn phòng đường Võ Văn Tần"),
            new Market("Đà Nẵng", "TP. Hồ Chí Minh", "Bình Thạnh", 10.8014, 106.7100,
                    "Cổng khu du lịch Văn Thánh", "Quầy lễ tân tòa nhà đường Điện Biên Phủ"),
            new Market("Cần Thơ", "TP. Hồ Chí Minh", "Phú Nhuận", 10.7991, 106.6802,
                    "Cổng công viên Gia Định", "Sảnh văn phòng đường Phan Xích Long"),
            new Market("Hải Phòng", "TP. Hồ Chí Minh", "Quận 7", 10.7297, 106.7218,
                    "Cổng công viên Cảnh Đồi", "Quầy bảo vệ tòa nhà đường Nguyễn Thị Thập"));

    private static final List<Garment> WARDROBE = List.of(
            new Garment("Áo sơ mi linen tay dài", "Muji", "Áo", "M", "Trắng kem", 235, 690,
                    "Vải linen mỏng thoáng, cổ và cổ tay còn sạch, có cúc dự phòng.", "1598033129183-c4f50c736f10", "linen"),
            new Garment("Quần jeans cạp cao ống đứng", "Uniqlo", "Quần", "M", "Xanh", 275, 799,
                    "Denim mềm, gấu chưa cắt, khóa kéo và đường chỉ còn tốt.", "1542272604-787c3835535d", "jeans"),
            new Garment("Đầm hoa midi cổ vuông", "Zara", "Váy/Đầm", "S", "Xanh", 320, 999,
                    "Có lớp lót mỏng, khóa lưng trơn, chiều dài qua gối.", "1595777457583-95e059d581b8", "floral"),
            new Garment("Áo hoodie khóa kéo", "H&M", "Áo khoác", "L", "Xám", 260, 749,
                    "Nỉ dày vừa, khóa kéo hoạt động tốt, bo tay còn ôm.", "1556821840-3a63f95609a7", "hoodie"),
            new Garment("Áo thun cotton cổ tròn", "H&M", "Áo", "M", "Trắng", 105, 299,
                    "Dáng rộng vừa, cổ áo còn đứng, mặt vải không có vết ố.", "1521572163474-6864f9cf17ab", "tee"),
            new Garment("Chân váy tennis xếp ly", "H&M", "Váy/Đầm", "S", "Trắng", 165, 499,
                    "Nếp ly vẫn rõ, có quần lót bảo hộ và khóa bên hông.", "1583496661160-fb5886a0aaaa", "tennis"),
            new Garment("Áo len cổ lọ dệt mịn", "Uniqlo", "Áo", "L", "Be", 215, 590,
                    "Vải len mềm, tay dài, phần cổ áo không bai.", "1434389677669-e08b4cac3105", "turtleneck"),
            new Garment("Quần kaki lưng cao ống suông", "COS", "Quần", "M", "Be", 285, 890,
                    "Vải kaki đứng dáng, gấu nguyên, túi hai bên còn tốt.", "1594633312681-425c7b97ccd1", "chinos"),
            new Garment("Váy lụa midi hai dây", "Mango", "Váy/Đầm", "S", "Đỏ", 355, 1190,
                    "Vải rũ, bề mặt còn mịn, dây vai không sờn.", "1566174053879-31528523f8ae", "red-dress"),
            new Garment("Áo blazer một hàng cúc", "Mango", "Áo khoác", "M", "Kem", 395, 1490,
                    "Vai đứng vừa, có lớp lót và đủ cúc nguyên bản.", "1591047139829-d91aecb6caea", "blazer"));

    // Each line follows the order of the marketplace scenarios below.
    private static final List<String> COPY = """
            Sơ mi Muji màu kem, vai 40 cm, ngang ngực 50 cm. Mình hay khoác ngoài áo hai dây, mặc trời nóng vẫn ổn.|Đi làm đổi sang sơ mi xanh nên dư áo này.|||Mình ghé cổng Tao Đàn phía Nguyễn Thị Minh Khai tầm 18h20.
            Jeans xanh cạp cao, eo đo ngang 35 cm. Gấu còn nguyên, phần đầu gối đã mềm hơn lúc mới mua.|Mình muốn đổi sang quần ống rộng hơn.|||Mình nhận ở sảnh buổi trưa, nhắn mình xuống nhé.
            Đầm hoa nền xanh, có lót đến trên gối. Mình cao 1m58 mặc dài tới giữa bắp chân.|Mua đi đám cưới, mặc đúng một buổi.|||Gấp phần thân váy giúp mình, mình treo lại khi nhận.
            Hoodie xám khóa kéo, nỉ vừa phải, bo tay vẫn ôm. Có ít xù ở mặt trong tay áo.|Dọn bớt áo khoác trước khi chuyển phòng.|||Khoảng 19h mình mới ra tới, bạn đợi mình ở cổng nhé.
            Áo thun trắng H&M, ngang 48 cm. Cổ tròn không bai, hợp mặc bên trong sơ mi.|Mình có hai chiếc trắng gần giống nhau.|Kaki COS màu be, eo 70 cm, ống suông rộng vừa. Gấu chưa cắt, có thể lên lai theo chiều cao.|Đặt online, cạp lên cao hơn mình quen mặc.|Mình có mặt ở văn phòng đến 16h30.
            Chân váy xếp ly trắng, có quần bên trong. Đo eo 66 cm, khóa bên hông dễ kéo.|Đổi sang váy dài để đi làm.|||
            Áo len cổ lọ màu be, chất dệt mịn và không dày. Mình thường mặc thêm áo giữ nhiệt bên trong.|Màu be hơi chìm khi mình phối đồ.|||Mình qua phố sách lúc 17h45, mặc áo khoác xanh.
            Quần kaki be COS, vòng eo khoảng 71 cm. Túi sâu, gấu nguyên, đường ly giữa ống còn rõ.|Mình mặc đồ thoải mái hơn sau khi đổi chỗ làm.|||Nếu gửi ngày thường thì để ở quầy lễ tân giúp mình.
            Váy midi đỏ, dây mảnh và cổ đổ nhẹ. Mặt vải còn mịn, mặc với áo khoác đen rất hợp.|Mua cho chuyến đi chơi rồi ít có dịp mặc lại.|||Đóng túi riêng phần váy giúp mình nha.
            Blazer Mango màu kem, vai 39 cm. Thân có lót, cúc trước và cúc tay đầy đủ.|Form này hơi nghiêm so với đồ mình hay mặc.|Đầm hoa xanh cổ vuông, dáng ôm nhẹ ở eo, có khóa sau. Mình cao 1m62 mặc qua gối một chút.|Tủ hết chỗ treo váy dài.|Mình tới phố sách sau giờ tan làm, tầm 18h.
            Sơ mi linen Muji, tay dài gập lên vẫn đẹp. Vải kem hơi xuyên sáng nên mình mặc thêm áo lót mỏng.|Ít mặc sơ mi sau khi chuyển sang làm tại nhà.|Hoodie xám có hai túi trước, khóa trơn. Nỉ mặt trong mềm và đã giặt sạch.|Mình giữ lại chiếc màu đen, pass chiếc xám.|Mình nhận được chiều nay, bạn báo khi gửi nhé.
            Jeans Uniqlo ống đứng, xanh chàm hơi bạc ở đùi. Eo 72 cm, chiều dài đo từ cạp là 98 cm.|Chiều dài hơi thừa với mình, chưa đem đi cắt.|Thun cotton trắng cổ tròn, dài 64 cm. Cổ vẫn ôm, thân áo phẳng, không in hình.|Đổi sang size lớn để mặc rộng hơn.|Giờ hành chính gửi ở sảnh Trần Phú giúp mình.
            Đầm hoa Zara cổ vuông, màu xanh nhạt. Có lót, phần vai không co giãn, hợp người thường mặc S.|Lưng hơi chật nên mình pass lại.|Váy tennis trắng có quần lót liền. Ly còn đứng sau khi phơi, eo đo ngang 32 cm.|Mình không còn đi đánh tennis đều.|Mình hẹn ở cổng khu du lịch Văn Thánh nhé.
            Hoodie có khóa kéo và mũ hai lớp. Size L, ngang 57 cm, mặc rộng với người mặc M.|Đặt nhầm size cho em, thử ở nhà rồi cất tủ.|Len cổ lọ Uniqlo màu be, dệt mỏng, bo cổ không bai. Có thể mặc dưới blazer.|Mình chuyển vào chỗ thời tiết nóng hơn.|Để mình nhận vào sáng mai nếu kịp gửi.
            Áo thun H&M trắng ngà, cotton hơi dày. Phần cổ trong đã giặt sạch, hợp phối quần jeans xanh.|Mình thích áo ngắn hơn một chút.|Quần COS ống suông, cạp cao, hai túi trước nằm phẳng. Eo đo ngang 36 cm.|Mua theo size cũ, giờ mặc hơi rộng.|
            Váy tennis H&M màu trắng, eo 65 cm. Nếp ly nhỏ, quần lót liền cùng màu.|Mình mua thêm một chiếc đen dễ phối hơn.|Váy hai dây Mango, đỏ sẫm, chiều dài 104 cm tính cả dây. Dây vai và đường may nách còn chắc.|Mua để chụp hình, dùng xong cất trong túi áo.|Mình đứng gần lối xuống bến, khoảng 7 giờ tối.
            Áo len be cổ lọ Uniqlo, hợp mặc trong phòng lạnh. Chiều ngang 51 cm, tay không bị giãn.|Mùa này mình mặc cardigan nhiều hơn.|Blazer kem Mango có lót, túi hai bên còn chỉ lược. Phần vai có độ đứng nhẹ.|Mình thử với sơ mi đi làm thấy hơi dài.|Mình nhận ở sảnh, bọc giúp mình một lớp giấy ngoài áo.
            Quần kaki COS màu cát, ống suông và gấu thẳng. Mình cao 1m62 mặc vừa chạm mu bàn chân.|Mình hay đi dép thấp nên ít mặc quần dài này.|Sơ mi Muji tay dài màu kem, linen nhăn nhẹ tự nhiên. Có cúc dự phòng trong mép áo.|Muốn bớt mấy áo màu sáng trong tủ.|Nếu giao sau 17h thì để lại với bảo vệ nhé.
            Váy lụa đỏ Mango, dáng suông theo người. Khóa và dây còn chắc, mình treo trong túi vải.|Gần đây ít đi tiệc nên mình để lại cho bạn nào cần.|Uniqlo jeans xanh ống đứng, cạp cao 27 cm. Denim đã mềm, không vá hay cắt gấu.|Mình chuyển sang mặc jeans lưng thấp.|Chiều thứ sáu mình ra bến, bạn xem khoảng 18h được không?
            Blazer Mango kem, thân dài 65 cm, vai 40 cm. Mình mặc hai lần, lót phía trong còn sạch.|Thay sang blazer màu tối dễ đi làm hơn.|Đầm hoa Zara dáng midi, tay ngắn, lưng khóa kéo. Có lót mỏng, eo đo ngang 33 cm.|Mặc rồi thấy dáng ôm hơn mình thích.|Mình đổi ca nên nhờ gửi trong khung giờ từ 14h đến 16h.
            Linen Muji màu trắng ngà, form thẳng, vai 41 cm. Hợp khoác ngoài áo thun, nên phơi trên móc để đỡ nhăn.|Mình đã có chiếc trắng dày hơn để mặc đi làm.|Hoodie H&M màu xám tro. Mũ rộng, hai túi còn nguyên, đầu khóa không tróc sơn.|Mua trước chuyến du lịch, về nhà hiếm khi dùng.|Bạn báo trước để mình nhờ bạn ở lễ tân nhận.
            Jeans xanh Uniqlo, ống đứng, gấu 18 cm. Eo vừa khoảng 71 cm, đã giặt và phơi khô.|Mình đổi sang quần sáng màu để mặc hè.|Thun trắng H&M size M, form thẳng hơi rộng. Cổ áo không ố, đường may vai phẳng.|Mình thích áo có cổ hơn.|Mình xin hẹn ở bậc thềm Nhà hát sau 18h15.
            Váy hoa midi Zara, nền xanh, cổ vuông và khóa lưng. Lót còn nguyên, chiều dài 108 cm.|Mình mua lúc đi chơi nhưng màu này ít hợp đồ có sẵn.|Chân váy tennis trắng size S, có quần liền, ly chạy quanh thân. Cạp 64 cm.|Pass vì vòng eo mặc hơi sát khi ngồi.|Bạn gói gọn giúp mình để lễ tân dễ cất nhé.
            Hoodie khóa kéo H&M màu xám, vai rơi nhẹ. Nỉ bên trong còn mềm, không bị giãn ở bo gấu.|Mình được tặng một chiếc cùng kiểu.|Uniqlo len cổ lọ be, sợi mịn và mỏng. Tay dài tới cổ tay, giặt được ở chế độ nhẹ.|Mình hay bị nóng cổ nên chuyển sang cổ tròn.|
            Thun cotton trắng cổ tròn, size M, dài 62 cm. Phần lai và nách không bung chỉ, mình giặt sẵn rồi.|Dọn tủ, ưu tiên giữ mấy chiếc thun tối màu.|Kaki COS màu be nhạt, form suông từ hông, gấu còn zin. Đo dài 96 cm.|Cạp cao quá với dáng mình.|Mình có thể qua quảng trường Nhà hát lúc 17h30.
            """.lines().toList();

    private MarketplaceSeedFixture() {}

    static List<Activity> activities() {
        var accounts = MembershipSeedFixture.scenarios();
        var activities = new ArrayList<Activity>();
        var albumNumbers = new HashMap<String, Integer>();
        for (int marketIndex = 0; marketIndex < MARKETS.size(); marketIndex++) {
            Market market = MARKETS.get(marketIndex);
            var local = accounts.stream().filter(account -> account.locationLabel().equals(market.accountCity())).toList();
            List<Integer> sellerIndexes = List.of(0, 1, 2, local.size() - 2, local.size() - 1);
            for (int position = 0; position < sellerIndexes.size(); position++) {
                int index = activities.size();
                int sellerIndex = sellerIndexes.get(position);
                var seller = local.get(sellerIndex);
                var buyer = local.get((sellerIndex + 3) % local.size());
                OrderStatus status = switch (index) {
                    case 4, 17, 22 -> OrderStatus.CONFIRMED;
                    case 9, 24 -> OrderStatus.PENDING;
                    case 12, 21 -> OrderStatus.CANCELLED;
                    default -> OrderStatus.COMPLETED;
                };
                String[] copy = COPY.get(index).split("\\|", -1);
                Listing listing = WARDROBE.get(index % WARDROBE.size()).listing(market, index, copy[0], copy[1], albumNumbers);
                Listing boostListing = status == OrderStatus.COMPLETED && index < 9
                        ? listing : WARDROBE.get((index + 3) % WARDROBE.size())
                                .listing(market, index + 1, copy[2], copy[3], albumNumbers);
                activities.add(new Activity(index + 1, seller, buyer, market, listing, boostListing,
                        index % 3 == 0 ? DeliveryType.MEETUP : DeliveryType.SHIP, status,
                        copy[4].isBlank() ? null : copy[4]));
            }
        }
        return List.copyOf(activities);
    }

    record Activity(int number, MembershipSeedFixture.Scenario seller, MembershipSeedFixture.Scenario buyer,
                    Market market, Listing listing, Listing boostListing,
                    DeliveryType deliveryType, OrderStatus status, String buyerNote) {}

    record Market(String accountCity, String city, String district, double latitude, double longitude,
                  String meetup, String receivingPoint) {
        String label() { return district + ", " + city; }
    }

    record Listing(ProductRequest request, String previousDescription, String previousReason,
                   SeedProductPhotos.Gallery gallery) {}

    private record Garment(String title, String brand, String category, String size, String color, int price,
                           int originalPrice, String description, SeedProductPhotos.Gallery gallery) {
        Garment(String title, String brand, String category, String size, String color, int price,
                int originalPrice, String description, String previousPhoto, String gallery) {
            this(title, brand, category, size, color, price, originalPrice, description,
                    new SeedProductPhotos.Gallery(previousPhoto, gallery));
        }

        Listing listing(Market market, int index, String description, String reason,
                        Map<String, Integer> albumNumbers) {
            int albumNumber = albumNumbers.compute(gallery.slug(), (slug, previous) ->
                    previous == null ? (SeedProductPhotos.usedByMvp(gallery) ? 2 : 1) : previous + 1);
            var album = gallery.variant(albumNumber);
            var request = new ProductRequest(title, brand, category, size, color, index % 3 == 0 ? "Như mới" : "Tốt",
                    BigDecimal.valueOf((price + index % 5 * 5) * 1_000L), BigDecimal.valueOf(originalPrice * 1_000L),
                    BigDecimal.valueOf(20_000 + index % 4 * 5_000L), description, reason, market.label(),
                    market.latitude() + index * 0.0002, market.longitude() - index * 0.0002,
                    album.images(),
                    Set.of(DeliveryType.SHIP, DeliveryType.MEETUP));
            return new Listing(request, this.description,
                    index % 2 == 0 ? "Dọn tủ, ít sử dụng" : "Form rộng hơn mong đợi", album);
        }
    }
}
