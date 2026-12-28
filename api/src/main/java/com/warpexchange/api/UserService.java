package com.warpexchange.api;

import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Service;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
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

    /** 用户记录。passwordHash 是 BCrypt 哈希，不是明文。 */
    public record User(long id, String email, String passwordHash, long createdAt) {
    }

    /** 登录结果：token 是登录凭证，userId 是用户编号。 */
    public record LoginResult(String token, long userId, String email) {
    }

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

    /** 用 token 换 userId，token 无效返回 null。 */
    public Long authenticate(String token) {
        return token == null ? null : sessions.get(token);
    }

    /** 登出：注销 token。 */
    public void logout(String token) {
        if (token != null) {
            sessions.remove(token);
        }
    }

    /** 邮箱规范化：去空格、转小写、简单格式校验。 */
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
