package com.warpexchange.api;

// BCrypt 密码哈希（只引加密包，不引整套 Spring Security）
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
// Spring 服务注解
import org.springframework.stereotype.Service;

// Map 接口
import java.util.Map;
// UUID：生成随机登录 token
import java.util.UUID;
// 并发安全的 Map：用户表和登录态表
import java.util.concurrent.ConcurrentHashMap;
// 原子自增长整型：分配用户 ID
import java.util.concurrent.atomic.AtomicLong;

/**
 * 用户服务：注册、登录、登录态校验。
 *
 * <p>安全要点：
 * <ul>
 *   <li>密码只存 BCrypt 哈希，明文不落盘、不进日志。
 *       BCrypt 自带随机盐，两个用户同密码哈希也不同，
 *       且故意算得慢，拖慢暴力破解；</li>
 *   <li>登录成功发随机 token，客户端后续请求带 token，
 *       服务端查 token 得到 userId。userId 绝不信客户端自报，
 *       否则改个参数就能冒充别人下单撤单；</li>
 *   <li>用户 ID 从 2 开始，1 号留给资产系统的负债账户。</li>
 * </ul>
 *
 * <p>当前内存存储，重启丢失。MySQL 装好后换数据库实现，
 * 方法签名保持不变，Controller 不用改。
 */
@Service
public class UserService {

    /**
     * 用户记录。passwordHash 是 BCrypt 哈希，不是明文。
     *
     * @param id           用户 ID（从 2 开始，1 号是负债账户）
     * @param email        规范化后的邮箱（小写）
     * @param passwordHash BCrypt 密码哈希
     * @param createdAt    注册时间（毫秒时间戳）
     */
    public record User(long id, String email, String passwordHash, long createdAt) {
    }

    /**
     * 登录结果：token 是登录凭证，userId 是用户编号。
     *
     * @param token  随机登录凭证，客户端后续放在 Authorization: Bearer 头里
     * @param userId 用户 ID
     * @param email  用户邮箱
     */
    public record LoginResult(String token, long userId, String email) {
    }

    /** 密码加密器：BCrypt 自带随机盐，加密慢以拖慢暴力破解。 */
    private final BCryptPasswordEncoder passwordEncoder = new BCryptPasswordEncoder();

    /** 邮箱 → 用户。邮箱统一小写存储，避免大小写重复注册。 */
    private final Map<String, User> usersByEmail = new ConcurrentHashMap<>();

    /** token → userId，登录态表。 */
    private final Map<String, Long> sessions = new ConcurrentHashMap<>();

    /** 下一个用户 ID，从 2 开始，1 号是负债账户。 */
    private final AtomicLong nextUserId = new AtomicLong(2);

    /**
     * 注册新用户。
     *
     * @param email    邮箱，不区分大小写
     * @param password 密码明文，至少 6 位
     * @return 新建的用户记录
     * @throws IllegalArgumentException 邮箱格式不对、密码太短或邮箱已注册
     */
    public User register(String email, String password) {
        String normalizedEmail = normalizeEmail(email);
        if (password == null || password.length() < 6) {
            throw new IllegalArgumentException("password must be at least 6 characters");
        }
        User user = new User(nextUserId.getAndIncrement(), normalizedEmail,
                passwordEncoder.encode(password), System.currentTimeMillis());
        // putIfAbsent 原子操作：并发注册同一邮箱只有一个成功
        if (usersByEmail.putIfAbsent(normalizedEmail, user) != null) {
            throw new IllegalArgumentException("email already registered");
        }
        return user;
    }

    /**
     * 登录：校验密码，成功发 token。
     * 邮箱不存在和密码错误返回同样的错误，不泄露邮箱是否注册过。
     *
     * @param email    邮箱
     * @param password 密码明文
     * @return 登录结果（token、userId、邮箱）
     * @throws IllegalArgumentException 邮箱或密码错误
     */
    public LoginResult login(String email, String password) {
        User user = usersByEmail.get(normalizeEmail(email));
        if (user == null || password == null
                || !passwordEncoder.matches(password, user.passwordHash())) {
            throw new IllegalArgumentException("invalid email or password");
        }
        String token = UUID.randomUUID().toString();
        sessions.put(token, user.id());
        return new LoginResult(token, user.id(), user.email());
    }

    /**
     * 用 token 换 userId，token 无效返回 null。
     *
     * @param token 登录凭证，可为 null
     * @return 对应的 userId，无效或 null 时返回 null
     */
    public Long authenticate(String token) {
        return token == null ? null : sessions.get(token);
    }

    /**
     * 登出：注销 token。
     *
     * @param token 要注销的登录凭证，null 时忽略
     */
    public void logout(String token) {
        if (token != null) {
            sessions.remove(token);
        }
    }

    /**
     * 邮箱规范化：去空格、转小写、简单格式校验。
     *
     * @param email 原始邮箱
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
