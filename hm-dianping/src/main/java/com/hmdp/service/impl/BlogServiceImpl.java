package com.hmdp.service.impl;

import cn.hutool.core.bean.BeanUtil;
import cn.hutool.core.util.BooleanUtil;
import cn.hutool.core.util.StrUtil;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.hmdp.dto.Result;
import com.hmdp.dto.ScrollResult;
import com.hmdp.dto.UserDTO;
import com.hmdp.entity.Blog;
import com.hmdp.entity.Follow;
import com.hmdp.entity.User;
import com.hmdp.mapper.BlogMapper;
import com.hmdp.service.IBlogService;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.hmdp.service.IFollowService;
import com.hmdp.utils.RedisConstants;
import com.hmdp.utils.SystemConstants;
import com.hmdp.utils.UserHolder;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ZSetOperations;
import org.springframework.stereotype.Service;

import javax.annotation.Resource;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * <p>
 *  服务实现类
 * </p>
 */
@Service
public class BlogServiceImpl extends ServiceImpl<BlogMapper, Blog> implements IBlogService {

    @Resource
    private UserServiceImpl userService;

    @Resource
    private StringRedisTemplate stringRedisTemplate;

    @Resource
    private IFollowService followService;

    @Override
    public Result queryHotBlog(Integer current) {
        // 根据用户查询
        Page<Blog> page = query()
                .orderByDesc("liked")
                .page(new Page<>(current, SystemConstants.MAX_PAGE_SIZE));
        // 获取当前页数据
        List<Blog> records = page.getRecords();
        // 查询用户
        records.forEach(this::queryBlogUser);

        UserDTO user = UserHolder.getUser();
        if (user == null) {
            records.forEach(blog -> blog.setIsLike(false));
        } else {
            records.forEach(this::isBlogLiked);
        }

        return Result.ok(records);
    }

    @Override
    public Result queryBlogById(Long id) {
        Blog blog = getById(id);

        if (blog == null) {
            return Result.fail("访问的博客不存在！");
        }

        // 注意：还应该返回博客所属的用户信息和博客点赞信息
        queryBlogUser(blog);
        isBlogLiked(blog);

        return Result.ok(blog);
    }

    @Override
    public Result saveBlog(Blog blog) {
        if (blog.getShopId() == null) {
            return Result.fail("未选择关联商铺！");
        }

        // 获取登录用户
        UserDTO user = UserHolder.getUser();
        blog.setUserId(user.getId());

        // 保存探店博文
        boolean isSave = save(blog);
        if (!isSave) {
            return Result.fail("保存博客失败！");
        }

        // 将新发布的博客 id 推送给所有粉丝的收件箱
        List<Follow> fans = followService.query().eq("follow_user_id", user.getId()).list();
        for (Follow fan: fans) {
            String feedKey = RedisConstants.FEED_KEY + fan.getUserId();
            stringRedisTemplate.opsForZSet().add(feedKey, String.valueOf(blog.getId()), System.currentTimeMillis());
        }

        // 返回id
        return Result.ok(blog.getId());
    }

    @Override
    public Result likeBlog(Long id) {
        Long userId = UserHolder.getUser().getId();
        String key = RedisConstants.BLOG_LIKED_KEY + id;

        // 没有点赞过
        Boolean isAdd = stringRedisTemplate.opsForZSet().add(key, userId.toString(), System.currentTimeMillis());
        if (BooleanUtil.isTrue(isAdd)) {
            update().setSql("liked = liked + 1").eq("id", id).update();
            return Result.ok();
        }

        // 点赞过
        Long remove = stringRedisTemplate.opsForZSet().remove(key, userId.toString());
        if (remove != null && remove == 1) {
            update().setSql("liked = liked - 1").eq("id", id).update();
        }

        return Result.ok();
    }

    @Override
    public Result queryBlogLikedUser(Long id) {
        String key = RedisConstants.BLOG_LIKED_KEY + id;

        // 查询博客最早点赞的前五名 zrange key 0 4
        Set<String> top5 = stringRedisTemplate.opsForZSet().range(key, 0, 4);

        if (top5 == null || top5.isEmpty()) {
            return Result.ok(Collections.emptyList());
        }

        List<Long> ids = top5.stream().map(Long::valueOf).collect(Collectors.toList());

        String idStr = StrUtil.join(",", ids);
        List<UserDTO> userDTOS = userService.query()
                .in("id", ids).last("ORDER BY FIELD(id," + idStr + ")").list()
                .stream()
                .map(user -> BeanUtil.copyProperties(user, UserDTO.class))
                .collect(Collectors.toList());

        return Result.ok(userDTOS);
    }

    @Override
    public Result queryBlogByUserId(Long id, Integer current) {
        Page<Blog> blogPage = query()
                .eq("user_id", id)
                .page(new Page<>(current, SystemConstants.MAX_PAGE_SIZE));

        List<Blog> blogs = blogPage.getRecords();

        return Result.ok(blogs);
    }

    @Override
    public Result queryBlogOfFollow(Long max, Integer offset) {
        // 获取当前用户
        Long userId = UserHolder.getUser().getId();

        // 获取当前用户的收件箱
        String key = RedisConstants.FEED_KEY + userId.toString();
        // Redis 命令: ZREVRANGEBYSCORE key Max Min LIMIT offset count
        Set<ZSetOperations.TypedTuple<String>> typedTuples
                = stringRedisTemplate.opsForZSet()
                    .reverseRangeByScoreWithScores(key, 0, max, offset, 2);     // 五个参数：key, min, max, offset, count

        if (typedTuples == null || typedTuples.isEmpty()) {     // 若是空或者没有数据，说明没有新推送，则直接返回即可
            return Result.ok();
        }

        // 遍历收件箱的数据，取出博客的 id 和 最后相同时间戳的个数
        ArrayList<Long> blogIds = new ArrayList<>(typedTuples.size());
        long minTime = 0;
        int lastTimeCounts = 1;
        for (ZSetOperations.TypedTuple<String> typedTuple : typedTuples) {
            String blogIdStr = typedTuple.getValue();
            blogIds.add(Long.valueOf(blogIdStr));

            long time = typedTuple.getScore().longValue();
            if (time == minTime) {
                lastTimeCounts ++;
            } else {
                minTime = time;
                lastTimeCounts = 1;
            }
        }

        String blogIdsStr = StrUtil.join(",", blogIds);
        List<Blog> blogs = query()
                .in("id", blogIds)
                .last("ORDER BY FIELD(id," + blogIdsStr + ")")
                .list();

        // 注意还要返回每个博客关联的博主信息和点赞信息
        for (Blog blog : blogs) {
            queryBlogUser(blog);
            isBlogLiked(blog);
        }

        ScrollResult scrollResult = new ScrollResult();
        scrollResult.setList(blogs);
        scrollResult.setOffset(lastTimeCounts);
        scrollResult.setMinTime(minTime);

        return Result.ok(scrollResult);
    }

    // ============================== 私有方法 ==================================
    /**
     * 通过博客关联用户信息
     * @param blog
     */
    private void queryBlogUser(Blog blog) {
        Long userId = blog.getUserId();
        User user = userService.getById(userId);
        blog.setName(user.getNickName());
        blog.setIcon(user.getIcon());
    }

    private void isBlogLiked(Blog blog) {
        Long userId = UserHolder.getUser().getId();

        String key = RedisConstants.BLOG_LIKED_KEY + blog.getId();
        Double score = stringRedisTemplate.opsForZSet().score(key, userId.toString());

        blog.setIsLike(score != null);
    }


}
