package com.hmdp.service;

import com.hmdp.dto.Result;
import com.hmdp.entity.Blog;
import com.baomidou.mybatisplus.extension.service.IService;

/**
 * <p>
 *  服务类
 * </p>
 *
 * @author 虎哥
 * @since 2021-12-22
 */
public interface IBlogService extends IService<Blog> {

    public Result queryBlogById(Long id);

    public Result queryHotBlog(Integer current);

    public Result saveBlog(Blog blog);

    Result likeBlog(Long id);

    Result queryBlogLikedUser(Long id);

    Result queryBlogByUserId(Long id, Integer current);

    Result queryBlogOfFollow(Long max, Integer offset);
}
