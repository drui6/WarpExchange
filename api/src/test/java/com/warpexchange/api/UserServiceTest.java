package com.warpexchange.api;

// 用户服务里的两个返回类型
import com.warpexchange.api.UserService.LoginResult;
import com.warpexchange.api.UserService.User;
// JUnit 测试注解
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

// 并发 Map：模拟 Redis 里的 session 表
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
// 并发测试工具
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

// 断言：相等 / 为假 / 不相等 / 非空 / 为空 / 抛异常 / 为真
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 用户服务测试：注册校验、密码哈希、登录发 token、登出、并发注册与落库重启不丢。
 */
class UserServiceTest {

    /** 模拟 Redis session 表，每个测试清空，同一测试内多个服务实例共享。 */
    private Map<String, String> sessions;

    /** 每个测试前重置模拟 Redis 表。 */
    @BeforeEach
    void setUp() {
        sessions = new ConcurrentHashMap<>();
    }

    /**
     * 创建一个连到独立内存库与模拟 Redis 的用户服务，每个测试一份互不干扰的数据。
     *
     * @return 用户服务实例
     */
    private UserService newService() {
        return new UserService(TestDatabase.newJdbcTemplate(), TestRedis.newTemplate(sessions));
    }

    /** 注册：邮箱去空格转小写、只存 BCrypt 哈希、用户 ID 从 2 开始分配。 */
    @Test
    void registerShouldNormalizeEmailHashPasswordAndAssignIdsFromTwo() {
        UserService service = newService();

        User alice = service.register("  Alice@Example.COM  ", "secret123");
        User bob = service.register("bob@example.com", "another123");

        assertEquals(2, alice.id());
        assertEquals(3, bob.id());
        assertEquals("alice@example.com", alice.email());
        assertEquals("bob@example.com", bob.email());
        assertTrue(alice.createdAt() > 0);
        // 只存 BCrypt 哈希，不存明文
        assertNotEquals("secret123", alice.passwordHash());
        assertFalse(alice.passwordHash().contains("secret123"));
        assertTrue(alice.passwordHash().startsWith("$2"));
        // BCrypt 自带随机盐：同密码哈希也不同
        User carol = service.register("carol@example.com", "secret123");
        assertNotEquals(alice.passwordHash(), carol.passwordHash());
    }

    /** 注册拒绝 null、空串和格式非法的邮箱。 */
    @Test
    void registerShouldRejectInvalidEmail() {
        UserService service = newService();

        assertThrows(IllegalArgumentException.class, () -> service.register(null, "secret123"));
        assertThrows(IllegalArgumentException.class, () -> service.register("", "secret123"));
        assertThrows(IllegalArgumentException.class, () -> service.register("plain", "secret123"));
        assertThrows(IllegalArgumentException.class, () -> service.register("a@", "secret123"));
        assertThrows(IllegalArgumentException.class, () -> service.register("@b.com", "secret123"));
        assertThrows(IllegalArgumentException.class, () -> service.register("a b@c.com", "secret123"));
    }

    /** 注册拒绝不足 6 位或为 null 的密码。 */
    @Test
    void registerShouldRejectShortOrNullPassword() {
        UserService service = newService();

        assertThrows(IllegalArgumentException.class,
                () -> service.register("a@b.com", "12345"));
        assertThrows(IllegalArgumentException.class,
                () -> service.register("a@b.com", null));
    }

    /** 重复邮箱（不区分大小写）注册失败，提示 email already registered。 */
    @Test
    void registerDuplicateEmailShouldFailRegardlessOfCase() {
        UserService service = newService();
        service.register("alice@example.com", "secret123");

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> service.register("ALICE@example.com", "secret456"));
        assertEquals("email already registered", ex.getMessage());
    }

    /** 登录成功返回非空 token，token 能换回对应用户 ID。 */
    @Test
    void loginShouldReturnTokenThatAuthenticatesToUserId() {
        UserService service = newService();
        User user = service.register("alice@example.com", "secret123");

        LoginResult login = service.login("Alice@Example.com", "secret123");

        assertNotNull(login.token());
        assertFalse(login.token().isBlank());
        assertEquals(user.id(), login.userId());
        assertEquals("alice@example.com", login.email());
        assertEquals(user.id(), service.authenticate(login.token()));
        // Redis 里以 session:<token> 为键保存 userId
        assertEquals(String.valueOf(user.id()), sessions.get("session:" + login.token()));
    }

    /** 密码错误和邮箱不存在返回同样的错误，不泄露邮箱是否注册过。 */
    @Test
    void loginShouldNotRevealWhetherEmailExists() {
        UserService service = newService();
        service.register("alice@example.com", "secret123");

        IllegalArgumentException wrongPassword = assertThrows(IllegalArgumentException.class,
                () -> service.login("alice@example.com", "wrong-pass"));
        IllegalArgumentException unknownEmail = assertThrows(IllegalArgumentException.class,
                () -> service.login("nobody@example.com", "secret123"));

        // 两种失败返回同样的错误信息，不泄露邮箱是否注册过
        assertEquals("invalid email or password", wrongPassword.getMessage());
        assertEquals(wrongPassword.getMessage(), unknownEmail.getMessage());
        // 密码为 null 同样按凭据错误处理
        assertThrows(IllegalArgumentException.class,
                () -> service.login("alice@example.com", null));
    }

    /** 两次登录发独立 token，登出只注销当前 token，不影响另一个。 */
    @Test
    void logoutShouldInvalidateTokenOnly() {
        UserService service = newService();
        service.register("alice@example.com", "secret123");
        LoginResult first = service.login("alice@example.com", "secret123");
        LoginResult second = service.login("alice@example.com", "secret123");
        // 两次登录各自发独立 token
        assertNotEquals(first.token(), second.token());

        service.logout(first.token());

        assertNull(service.authenticate(first.token()));
        assertEquals(first.userId(), service.authenticate(second.token()));
    }

    /** 未知 token 和 null 都返回 null，登出无效 token 不抛异常。 */
    @Test
    void authenticateShouldReturnNullForUnknownOrNullToken() {
        UserService service = newService();
        service.register("alice@example.com", "secret123");
        service.login("alice@example.com", "secret123");

        assertNull(service.authenticate("not-a-real-token"));
        assertNull(service.authenticate(null));
        // 登出 null 和无效 token 不抛异常
        service.logout(null);
        service.logout("not-a-real-token");
    }

    /** 多线程并发注册同一邮箱：只有一个成功，其余全部抛重复注册异常。 */
    @Test
    void concurrentRegistrationWithSameEmailShouldLetOnlyOneSucceed() throws Exception {
        UserService service = newService();
        int threads = 4;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(threads);
        AtomicInteger success = new AtomicInteger();
        AtomicInteger duplicate = new AtomicInteger();

        for (int i = 0; i < threads; i++) {
            pool.submit(() -> {
                try {
                    start.await();
                    service.register("same@example.com", "secret123");
                    success.incrementAndGet();
                } catch (IllegalArgumentException e) {
                    duplicate.incrementAndGet();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } finally {
                    done.countDown();
                }
            });
        }
        start.countDown();
        assertTrue(done.await(10, TimeUnit.SECONDS));
        pool.shutdownNow();

        assertEquals(1, success.get());
        assertEquals(threads - 1, duplicate.get());
        LoginResult login = service.login("same@example.com", "secret123");
        // 并发下失败注册也会消耗一个 ID，这里只保证拿到的是有效用户编号
        assertTrue(login.userId() >= 2);
    }

    /** 用户档案与 Redis token 都能跨重启保留：新建 UserService 后旧 token 仍有效。 */
    @Test
    void userAndSessionShouldPersistAcrossRestart() {
        var jdbcTemplate = TestDatabase.newJdbcTemplate();
        UserService beforeRestart = new UserService(jdbcTemplate, TestRedis.newTemplate(sessions));
        User registered = beforeRestart.register("alice@example.com", "secret123");
        LoginResult oldLogin = beforeRestart.login("alice@example.com", "secret123");

        // 新建服务实例相当于 API 进程重启：数据库和 Redis 都还在
        UserService afterRestart = new UserService(jdbcTemplate, TestRedis.newTemplate(sessions));

        assertEquals(registered.id(), afterRestart.authenticate(oldLogin.token()));
        LoginResult newLogin = afterRestart.login("alice@example.com", "secret123");
        assertEquals(registered.id(), newLogin.userId());
        assertEquals("alice@example.com", newLogin.email());
        assertEquals(registered.id(), afterRestart.authenticate(newLogin.token()));
        // 重复注册仍然被数据库唯一索引拦住
        assertThrows(IllegalArgumentException.class,
                () -> afterRestart.register("alice@example.com", "secret123"));
    }
}
