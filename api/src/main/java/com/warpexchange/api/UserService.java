package com.warpexchange.api;

// Spring 数据访问异常：邮箱唯一索引冲突时抛出
import org.springframework.dao.DuplicateKeyException;
// JdbcTemplate：执行 SQL 和查询用户记录
import org.springframework.jdbc.core.JdbcTemplate;
// 自增主键回填：插入后拿回数据库生成的用户 ID
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
// BCrypt 密码哈希：只存哈希不存明文
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
// Redis 字符串模板：读写 token 登录态
import org.springframework.data.redis.core.StringRedisTemplate;
// Spring 服务注解：注册为容器 Bean
import org.springframework.stereotype.Service;

// 时长类型：token 有效期
import java.time.Duration;
// JDBC 预编译语句与返回自增主键选项
import java.sql.PreparedStatement;
import java.sql.Statement;
// 列表接口：接收查询结果
import java.util.List;
// UUID：生成随机登录 token
import java.util.UUID;

/**
 * 用户服务：注册、登录、登录态校验。
 *
 * <p>用户档案存 MySQL，重启不丢；密码只存 BCrypt 哈希。
 * token 登录态存 Redis（7 天有效），API 重启或实例间共享均不掉线。
 *
 * <p>防重复注册靠邮箱唯一索引：并发注册同一邮箱，
 * 数据库只让一个插入成功，另一个抛 DuplicateKeyException，
 * 比应用层先查后插可靠，先查后插在并发下有竞态窗口。
 */
@Service
public class UserService {

    /**
     * 用户记录。passwordHash 是 BCrypt 哈希，不是明文。
     *
     * @param id           用户 ID（数据库自增，从 2 开始）
     * @param email        规范化后的邮箱
     * @param passwordHash BCrypt 密码哈希
     * @param createdAt    注册时间（毫秒时间戳）
     */
    public record User(long id, String email, String passwordHash, long createdAt) {
    }

    /**
     * 登录结果：token 是登录凭证，userId 是用户编号。
     *
     * @param token  登录凭证
     * @param userId 用户 ID
     * @param email  用户邮箱
     */
    public record LoginResult(String token, long userId, String email) {
    }

    /** JDBC 模板：执行用户表的插入与查询。 */
    private final JdbcTemplate jdbcTemplate;
    /** Redis 字符串模板：读写 session:&lt;token&gt; 登录态。 */
    private final StringRedisTemplate redisTemplate;
    /** BCrypt 编码器：注册时哈希密码，登录时校验密码。 */
    private final BCryptPasswordEncoder passwordEncoder = new BCryptPasswordEncoder();
    /** token 有效期：7 天不用自动失效。 */
    private static final Duration TOKEN_TTL = Duration.ofDays(7);

    /**
     * 创建用户服务。
     *
     * @param jdbcTemplate  JDBC 模板
     * @param redisTemplate Redis 字符串模板
     */
    public UserService(JdbcTemplate jdbcTemplate, StringRedisTemplate redisTemplate) {
        this.jdbcTemplate = jdbcTemplate;
        this.redisTemplate = redisTemplate;
    }

    /**
     * 注册新用户，插入数据库并拿回自增 ID。
     *
     * @param email    邮箱（会去空格转小写）
     * @param password 密码明文，至少 6 位
     * @return 新创建的用户记录
     * @throws IllegalArgumentException 邮箱格式不对、密码太短或邮箱已注册
     */
    public User register(String email, String password) {
        String normalizedEmail = normalizeEmail(email);
        if (password == null || password.length() < 6) {
            throw new IllegalArgumentException("password must be at least 6 characters");
        }
        String passwordHash = passwordEncoder.encode(password);
        long createdAt = System.currentTimeMillis();
        KeyHolder keyHolder = new GeneratedKeyHolder();
        try {
            jdbcTemplate.update(connection -> {
                PreparedStatement ps = connection.prepareStatement(
                        "INSERT INTO users (email, password_hash, created_at) VALUES (?, ?, ?)",
                        Statement.RETURN_GENERATED_KEYS);
                ps.setString(1, normalizedEmail);
                ps.setString(2, passwordHash);
                ps.setLong(3, createdAt);
                return ps;
            }, keyHolder);
        } catch (DuplicateKeyException e) {
            // 唯一索引拦下重复邮箱，转成业务异常给上层
            throw new IllegalArgumentException("email already registered");
        }
        long id = keyHolder.getKey().longValue();
        return new User(id, normalizedEmail, passwordHash, createdAt);
    }

    /**
     * 登录：查库校验密码，成功发 token。
     * 邮箱不存在和密码错误返回同样的错误，不泄露邮箱是否注册过。
     *
     * @param email    邮箱
     * @param password 密码明文
     * @return 登录结果：token、用户 ID 和邮箱
     * @throws IllegalArgumentException 邮箱或密码错误
     */
    public LoginResult login(String email, String password) {
        List<User> users = jdbcTemplate.query(
                "SELECT id, email, password_hash, created_at FROM users WHERE email = ?",
                (rs, rowNum) -> new User(rs.getLong("id"), rs.getString("email"),
                        rs.getString("password_hash"), rs.getLong("created_at")),
                normalizeEmail(email));
        if (users.isEmpty() || password == null
                || !passwordEncoder.matches(password, users.get(0).passwordHash())) {
            throw new IllegalArgumentException("invalid email or password");
        }
        User user = users.get(0);
        String token = UUID.randomUUID().toString();
        redisTemplate.opsForValue().set("session:" + token,
                String.valueOf(user.id()), TOKEN_TTL);
        return new LoginResult(token, user.id(), user.email());
    }

    /** 用 token 换 userId，token 无效或过期返回 null。 */
    public Long authenticate(String token) {
        if (token == null) {
            return null;
        }
        String userId = redisTemplate.opsForValue().get("session:" + token);
        return userId == null ? null : Long.valueOf(userId);
    }

    /** 登出：删除 Redis 里的 token。 */
    public void logout(String token) {
        if (token != null) {
            redisTemplate.delete("session:" + token);
        }
    }

    /**
     * 邮箱规范化：去空格、转小写、简单格式校验。
     *
     * @param email 原始邮箱，可为 null
     * @return 规范化后的邮箱
     * @throws IllegalArgumentException 邮箱为 null 或格式不合法
     */
    private static String normalizeEmail(String email) {
        if (email == null) {
            throw new IllegalArgumentException("email is required");
        }
        String normalized = email.trim().toLowerCase();
        int at = normalized.indexOf('@');
        if (at <= 0 || at == normalized.length() - 1 || normalized.contains(" ")) {
            throw new IllegalArgumentException("invalid email format");
        }
        return normalized;
    }
}
