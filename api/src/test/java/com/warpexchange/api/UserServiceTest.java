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

        // 注册 alice
        User alice = service.register("  Alice@Example.COM  ", "secret123");
        // 注册 bob
        User bob = service.register("bob@example.com", "another123");

        // 断言自增 ID 从 2 开始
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
        // 断言相同密码的哈希也不同（随机盐值）
        assertNotEquals(alice.passwordHash(), carol.passwordHash());
    }

    /** 注册拒绝 null、空串和格式非法的邮箱。 */
    @Test
    void registerShouldRejectInvalidEmail() {
        UserService service = newService();

        // 邮箱为 null 应拒绝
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

        // 密码太短应拒绝
        assertThrows(IllegalArgumentException.class,
                () -> service.register("a@b.com", "12345"));
        assertThrows(IllegalArgumentException.class,
                () -> service.register("a@b.com", null));
    }

    /** 重复邮箱（不区分大小写）注册失败，提示 email already registered。 */
    @Test
    void registerDuplicateEmailShouldFailRegardlessOfCase() {
        UserService service = newService();
        // 先注册一个账号
        service.register("alice@example.com", "secret123");

        // 重复注册应抛业务异常
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> service.register("ALICE@example.com", "secret456"));
        // 断言错误信息提示邮箱已注册
        assertEquals("email already registered", ex.getMessage());
    }

    /** 登录成功返回非空 token，token 能换回对应用户 ID。 */
    @Test
    void loginShouldReturnTokenThatAuthenticatesToUserId() {
        UserService service = newService();
        // 注册新账号
        User user = service.register("alice@example.com", "secret123");

        // 用正确密码登录
        LoginResult login = service.login("Alice@Example.com", "secret123");

        // 断言拿到非空 token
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
        // 先注册一个账号
        service.register("alice@example.com", "secret123");

        // 密码错误应抛异常
        IllegalArgumentException wrongPassword = assertThrows(IllegalArgumentException.class,
                () -> service.login("alice@example.com", "wrong-pass"));
        // 邮箱不存在也抛同样的异常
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
        // 注册账号并连续登录两次，拿到两个 token
        service.register("alice@example.com", "secret123");
        // 第一次登录
        LoginResult first = service.login("alice@example.com", "secret123");
        // 第二次登录
        LoginResult second = service.login("alice@example.com", "secret123");
        // 两次登录各自发独立 token
        assertNotEquals(first.token(), second.token());

        // 登出第一个 token
        service.logout(first.token());

        // 断言已登出的 token 失效
        assertNull(service.authenticate(first.token()));
        assertEquals(first.userId(), service.authenticate(second.token()));
    }

    /** 未知 token 和 null 都返回 null，登出无效 token 不抛异常。 */
    @Test
    void authenticateShouldReturnNullForUnknownOrNullToken() {
        UserService service = newService();
        // 先注册一个账号
        service.register("alice@example.com", "secret123");
        // 登录拿到 token
        service.login("alice@example.com", "secret123");

        // 断言未知 token 返回 null
        assertNull(service.authenticate("not-a-real-token"));
        assertNull(service.authenticate(null));
        // 登出 null 和无效 token 不抛异常
        service.logout(null);
        // 登出未知 token 不应抛异常
        service.logout("not-a-real-token");
    }

    /** 多线程并发注册同一邮箱：只有一个成功，其余全部抛重复注册异常。 */
    @Test
    void concurrentRegistrationWithSameEmailShouldLetOnlyOneSucceed() throws Exception {
        UserService service = newService();
        // 4 个线程并发注册同一邮箱
        int threads = 4;
        // 固定大小线程池
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        // 统一发令让线程同时起跑
        CountDownLatch start = new CountDownLatch(1);
        // 等待全部线程完成
        CountDownLatch done = new CountDownLatch(threads);
        // 注册成功计数
        AtomicInteger success = new AtomicInteger();
        // 重复注册计数
        AtomicInteger duplicate = new AtomicInteger();

        // 提交并发注册任务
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
        // 同时放行所有线程
        start.countDown();
        // 等待全部线程在超时内结束
        assertTrue(done.await(10, TimeUnit.SECONDS));
        // 关闭线程池
        pool.shutdownNow();

        // 断言只有一个线程注册成功
        assertEquals(1, success.get());
        assertEquals(threads - 1, duplicate.get());
        // 用注册成功的账号登录
        LoginResult login = service.login("same@example.com", "secret123");
        // 并发下失败注册也会消耗一个 ID，这里只保证拿到的是有效用户编号
        assertTrue(login.userId() >= 2);
    }

    /** 用户档案与 Redis token 都能跨重启保留：新建 UserService 后旧 token 仍有效。 */
    @Test
    void userAndSessionShouldPersistAcrossRestart() {
        var jdbcTemplate = TestDatabase.newJdbcTemplate();
        // 模拟重启前的服务实例，共用同一 Redis session 表
        UserService beforeRestart = new UserService(jdbcTemplate, TestRedis.newTemplate(sessions));
        // 注册新账号
        User registered = beforeRestart.register("alice@example.com", "secret123");
        // 登录拿到旧 token
        LoginResult oldLogin = beforeRestart.login("alice@example.com", "secret123");

        // 新建服务实例相当于 API 进程重启：数据库和 Redis 都还在
        UserService afterRestart = new UserService(jdbcTemplate, TestRedis.newTemplate(sessions));

        // 断言重启后旧 token 仍有效
        assertEquals(registered.id(), afterRestart.authenticate(oldLogin.token()));
        // 重启后的实例重新登录
        LoginResult newLogin = afterRestart.login("alice@example.com", "secret123");
        // 断言返回同一用户 ID
        assertEquals(registered.id(), newLogin.userId());
        assertEquals("alice@example.com", newLogin.email());
        assertEquals(registered.id(), afterRestart.authenticate(newLogin.token()));
        // 重复注册仍然被数据库唯一索引拦住
        assertThrows(IllegalArgumentException.class,
                () -> afterRestart.register("alice@example.com", "secret123"));
    }
}
