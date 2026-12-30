package com.warpexchange.push;

// Redis 字符串模板与值操作接口：测试替身类型
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

// 时长类型：匹配 set(key, value, Duration) 签名
import java.time.Duration;
// 内存 Map：替身背后共享的 session 表
import java.util.Map;

// Mockito：构造不连真实 Redis 的替身
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 测试用 Redis 替身：用内存 Map 模拟 StringRedisTemplate 的 set/get/delete，
 * 测试不依赖本机 Redis，多个 UserService 实例共享同一个 Map 即可模拟重启。
 */
final class TestRedis {

    /** 工具类不允许实例化。 */
    private TestRedis() {
    }

    /**
     * 创建一个绑定到指定内存 Map 的 StringRedisTemplate 替身。
     *
     * @param store 共享的 session 存储
     * @return 替身模板
     */
    static StringRedisTemplate newTemplate(Map<String, String> store) {
        @SuppressWarnings("unchecked")
        StringRedisTemplate template = mock(StringRedisTemplate.class);
        @SuppressWarnings("unchecked")
        // 值操作替身，背后读写共享 Map
        ValueOperations<String, String> ops = mock(ValueOperations.class);
        // opsForValue 返回值操作替身
        when(template.opsForValue()).thenReturn(ops);
        // set 写入 Map，忽略过期时间
        doAnswer(inv -> {
            store.put(inv.getArgument(0), inv.getArgument(1));
            return null;
        }).when(ops).set(anyString(), anyString(), any(Duration.class));
        // get 从 Map 读取
        when(ops.get(anyString())).thenAnswer(inv -> store.get(inv.getArgument(0)));
        // delete 从 Map 移除并返回是否删到
        when(template.delete(anyString()))
                .thenAnswer(inv -> store.remove(inv.getArgument(0)) != null);
        // 返回配置好的模板替身
        return template;
    }
}
