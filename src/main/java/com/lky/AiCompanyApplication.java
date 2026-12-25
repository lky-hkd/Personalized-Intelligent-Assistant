package com.lky;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration;
import org.springframework.boot.autoconfigure.jdbc.DataSourceTransactionManagerAutoConfiguration;
import org.mybatis.spring.boot.autoconfigure.MybatisAutoConfiguration;

/**
 * 暂未使用 MySQL/MyBatis，先排除数据源相关自动配置，避免启动时强制要求数据库连接。
 */
@SpringBootApplication(exclude = {
        DataSourceAutoConfiguration.class,
        DataSourceTransactionManagerAutoConfiguration.class,
        MybatisAutoConfiguration.class
})
public class AiCompanyApplication {

    public static void main(String[] args) {
        SpringApplication.run(AiCompanyApplication.class, args);
    }
}
