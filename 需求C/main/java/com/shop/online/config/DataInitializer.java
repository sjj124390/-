package com.shop.online.config;

import com.shop.online.repository.CustomerRepository;
import com.shop.online.repository.ProductRepository;
import com.shop.online.repository.SellerRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

/**
 * 首次启动时初始化唯一卖家账号与一个演示买家账号。
 * 卖家：admin / admin123
 * 买家：buyer / 123456
 */
@Component
public class DataInitializer implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(DataInitializer.class);

    private final SellerRepository sellerRepository;
    private final CustomerRepository customerRepository;
    private final PasswordEncoder passwordEncoder;

    private final ProductRepository products;

    public DataInitializer(ProductRepository products, SellerRepository sellerRepository,
                           CustomerRepository customerRepository,
                           PasswordEncoder passwordEncoder) {
        this.products = products;
        this.sellerRepository = sellerRepository;
        this.customerRepository = customerRepository;
        this.passwordEncoder = passwordEncoder;
    }

    @Override
    @org.springframework.transaction.annotation.Transactional
    public void run(ApplicationArguments args) {
        if (sellerRepository.count() == 0) {
            sellerRepository.insert("admin", passwordEncoder.encode("admin123"));
            log.info("已初始化卖家账号 admin");
        }
        if (!customerRepository.existsByUsername("buyer")) {
            customerRepository.insert("buyer", passwordEncoder.encode("123456"), "13800000000", "图书馆一楼大厅");
            log.info("已初始化演示买家账号 buyer");
        }
        if (products.count(null, null, null) == 0) {
            products.insert("便携骑行车灯", "三档亮度，USB 充电，附可拆卸车把支架。", new java.math.BigDecimal("59.00"), 12, null, null, "ON_SALE", null);
            products.insert("骑行保温水壶", "双层保温壶身，适配常用自行车水壶架。", new java.math.BigDecimal("29.90"), 16, null, null, "ON_SALE", null);
            products.insert("城市通勤尾包", "防泼水面料，适合收纳工具和备用内胎。", new java.math.BigDecimal("79.00"), 8, null, null, "ON_SALE", null);
            products.insert("折叠维修工具", "六角扳手和常用批头一体收纳，外出便于携带。", new java.math.BigDecimal("42.00"), 9, null, null, "ON_SALE", null);
            products.insert("轻量骑行头盔", "多孔通风，旋钮式头围调节，带有可拆衬垫。", new java.math.BigDecimal("129.00"), 5, null, null, "ON_SALE", null);
            products.insert("迷你便携打气筒", "适配美嘴与法嘴，附随车固定夹。", new java.math.BigDecimal("49.00"), 10, null, null, "ON_SALE", null);
        }
        log.info("在线购物系统（挑战需求 C）后端启动完成，接口前缀 /api");
    }
}
