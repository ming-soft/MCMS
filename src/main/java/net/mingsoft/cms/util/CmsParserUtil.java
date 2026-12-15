/**
 * The MIT License (MIT)
 * Copyright (c) 2012-present 铭软科技(mingsoft.net)
 * Permission is hereby granted, free of charge, to any person obtaining a copy of
 * this software and associated documentation files (the "Software"), to deal in
 * the Software without restriction, including without limitation the rights to
 * use, copy, modify, merge, publish, distribute, sublicense, and/or sell copies of
 * the Software, and to permit persons to whom the Software is furnished to do so,
 * subject to the following conditions:

 * The above copyright notice and this permission notice shall be included in all
 * copies or substantial portions of the Software.

 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
 * IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY, FITNESS
 * FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE AUTHORS OR
 * COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER LIABILITY, WHETHER
 * IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM, OUT OF OR IN
 * CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE SOFTWARE.
 */


package net.mingsoft.cms.util;

import cn.hutool.core.io.FileUtil;
import cn.hutool.core.map.MapUtil;
import cn.hutool.core.util.PageUtil;
import freemarker.core.ParseException;
import freemarker.template.MalformedTemplateNameException;
import freemarker.template.TemplateNotFoundException;
import net.mingsoft.base.constant.Const;
import net.mingsoft.basic.util.BasicUtil;
import net.mingsoft.basic.util.SpringUtil;
import net.mingsoft.cms.bean.CategoryBean;
import net.mingsoft.cms.constant.e.CategoryTypeEnum;
import net.mingsoft.cms.entity.CategoryEntity;
import net.mingsoft.config.MSProperties;
import net.mingsoft.mdiy.bean.PageBean;
import net.mingsoft.mdiy.biz.IModelBiz;
import net.mingsoft.mdiy.biz.impl.ModelBizImpl;
import net.mingsoft.mdiy.entity.ModelEntity;
import net.mingsoft.mdiy.util.ParserUtil;
import org.apache.commons.lang3.StringUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.File;
import java.io.IOException;
import java.util.*;

/**
 * 文章解析工具类
 */
public class CmsParserUtil {


    private final static String FIELD = "field";
    protected final static Logger LOG = LoggerFactory.getLogger(CmsParserUtil.class);

    /**
     * 功能描述：组装静态化/栏目预览共用的 FreeMarker 参数（不含栏目与分页）。
     *
     * 调用场景：renderList、renderBasic、generate 系列。
     *
     * @param htmlDir 静态目录名，如 html
     * @return 渲染参数 Map
     * @example buildParserParams("html");
     * @sideEffect 无写盘
     * @precondition 当前请求可取到应用信息
     * @postcondition 无
     */
    public static Map<String, Object> buildParserParams(String htmlDir) {
        Map<String, Object> map = new HashMap<String, Object>();
        map.put(ParserUtil.IS_DO, false);
        map.put(ParserUtil.TEMPLATE, MSProperties.upload.template);
        map.put(ParserUtil.HTML, htmlDir);
        if (BasicUtil.getWebsiteApp() != null) {
            map.put(ParserUtil.APP_DIR, BasicUtil.getWebsiteApp().getAppDir());
            map.put(ParserUtil.URL, BasicUtil.getWebsiteApp().getAppHostUrl());
            map.put(ParserUtil.APP_ID, BasicUtil.getWebsiteApp().getAppId());
        } else {
            map.put(ParserUtil.URL, BasicUtil.getUrl());
            map.put(ParserUtil.APP_DIR, BasicUtil.getApp().getAppDir());
        }
        String contextPath = BasicUtil.getContextPath();
        if (StringUtils.isNotBlank(contextPath) && "/".equalsIgnoreCase(contextPath)) {
            contextPath = "";
        }
        map.putIfAbsent(ParserUtil.CONTEXT_PATH, contextPath);
        return map;
    }

    /**
     * 功能描述：渲染栏目列表指定页（不落盘）。pageNo 从 1 起。
     *
     * 调用场景：CMS 预览接口渲染栏目列表页（不落盘）；静态化仍走 generateList。
     *
     * @param column 栏目
     * @param articleIdTotal 文章总数
     * @param htmlDir 静态目录名
     * @param pageNo 页码，小于 1 时按 1 处理
     * @return 渲染后的 HTML
     * @throws IOException 模板读取或解析失败
     * @example renderList(column, 20, "html", 1);
     * @sideEffect 无写盘
     * @precondition 栏目列表模板存在
     * @postcondition 无
     */
    public static String renderList(CategoryEntity column, int articleIdTotal, String htmlDir, int pageNo)
            throws TemplateNotFoundException, MalformedTemplateNameException, ParseException, IOException {
        PageBean page = new PageBean();
        page.setSize(ParserUtil.getPageSize(column.getCategoryListUrl(), 20));
        page.setRcount(articleIdTotal);
        int totalPageSize = PageUtil.totalPage(articleIdTotal, page.getSize());
        page.setTotal(totalPageSize);
        page.setPageNo(pageNo < 1 ? 1 : pageNo);

        Map<String, Object> parserParams = buildParserParams(htmlDir);
        parserParams.put(ParserUtil.PAGE, page);
        parserParams.put(ParserUtil.COLUMN, column);
        parserParams.put(ParserUtil.FIELD, column);

        if (column.getMdiyModelId() != null) {
            ModelEntity contentModel = (ModelEntity) SpringUtil.getBean(ModelBizImpl.class).getById(column.getMdiyModelId());
            if (contentModel != null) {
                parserParams.put(ParserUtil.TABLE_NAME, contentModel.getModelTableName());
            }
        }
        return ParserUtil.rendering(column.getCategoryListUrl(), parserParams);
    }

    /**
     * 功能描述：渲染单篇文章/封面页（不落盘）。
     *
     * 调用场景：CMS 预览接口渲染封面/详情页（不落盘）；静态化仍走 generateBasic。
     *
     * @param categoryBean 带 articleId 的栏目文章 Bean
     * @param preId 上一篇 ID，可空
     * @param nextId 下一篇 ID，可空
     * @param htmlDir 静态目录名
     * @return 渲染后的 HTML；模板不存在时返回 null
     * @throws IOException 模板读取或解析失败
     * @example renderBasic(bean, null, null, "html");
     * @sideEffect 无写盘
     * @precondition categoryBean 含栏目类型与内容模板
     * @postcondition 无
     */
    public static String renderBasic(CategoryBean categoryBean, String preId, String nextId, String htmlDir)
            throws IOException {
        if (categoryBean == null || categoryBean.getId() == null || categoryBean.getCategoryType() == null) {
            return null;
        }
        String columnUrl = categoryBean.getCategoryUrl();
        if (StringUtils.isBlank(columnUrl) || !FileUtil.exist(ParserUtil.buildTemplatePath(columnUrl))) {
            return null;
        }

        Map<String, Object> parserParams = buildParserParams(htmlDir);
        parserParams.put(ParserUtil.COLUMN, categoryBean);

        String columnContentModelId = categoryBean.getMdiyModelId();
        if (StringUtils.isNotBlank(columnContentModelId)) {
            ModelEntity contentModel = SpringUtil.getBean(IModelBiz.class).getById(columnContentModelId);
            if (contentModel != null) {
                parserParams.put(ParserUtil.TABLE_NAME, contentModel.getModelTableName());
            }
        }

        if (StringUtils.isNotBlank(categoryBean.getArticleId())) {
            parserParams.put(ParserUtil.ID, categoryBean.getArticleId());
        }

        PageBean page = new PageBean();
        if (StringUtils.isNotBlank(preId)) {
            page.setPreId(preId);
        }
        if (StringUtils.isNotBlank(nextId)) {
            page.setNextId(nextId);
        }
        parserParams.put(ParserUtil.PAGE, page);
        return ParserUtil.rendering(columnUrl, parserParams);
    }

    /**
     * 指定模板，指定路径进行生成静态页面，会自定识别pc与移动端
     *
     * @param templatePath 模板路径
     * @param targetPath   生成后的路径，默认生成的html文件，所以不能带.html后缀，
     * @throws IOException
     */
    public static void generate(String templatePath, String targetPath, String htmlDir) throws IOException {
        Map<String, Object> map = buildParserParams(htmlDir);
        map.put(ParserUtil.COLUMN, new CategoryEntity());
        String content = ParserUtil.rendering(templatePath, map);
        FileUtil.writeString(content, ParserUtil.buildHtmlPath(targetPath, htmlDir, map.get(ParserUtil.APP_DIR).toString()), Const.UTF8);
    }

    /**
     * 生成静态列表页
     *
     * @param column
     * @param articleIdTotal
     * @throws TemplateNotFoundException
     * @throws MalformedTemplateNameException
     * @throws ParseException
     * @throws IOException
     */
    public static void generateList(CategoryEntity column, int articleIdTotal, String htmlDir)
            throws TemplateNotFoundException, MalformedTemplateNameException, ParseException, IOException {
        try {
            // 文章的栏目模型编号
            PageBean page = new PageBean();

            //获取列表中的size
            page.setSize(ParserUtil.getPageSize(column.getCategoryListUrl(), 20));
            page.setRcount(articleIdTotal);

            int totalPageSize = PageUtil.totalPage(articleIdTotal, page.getSize());
            page.setTotal(totalPageSize);

            //全局参数设置
            Map<String, Object> parserParams = new HashMap<String, Object>();
            parserParams.put(ParserUtil.IS_DO, false);
            parserParams.put(ParserUtil.HTML, htmlDir);
            parserParams.put(ParserUtil.PAGE, page);
            parserParams.put(ParserUtil.TEMPLATE,  MSProperties.upload.template);

            //站点编号
            if (BasicUtil.getWebsiteApp() != null) {
                parserParams.put(ParserUtil.APP_DIR, BasicUtil.getWebsiteApp().getAppDir());
                parserParams.put(ParserUtil.URL, BasicUtil.getWebsiteApp().getAppHostUrl());
                parserParams.put(ParserUtil.APP_ID, BasicUtil.getWebsiteApp().getAppId());
            } else {
                parserParams.put(ParserUtil.URL, BasicUtil.getUrl());
                parserParams.put(ParserUtil.APP_DIR, BasicUtil.getApp().getAppDir());
            }

            parserParams.put(ParserUtil.COLUMN, column);
            //标签中使用field获取当前栏目
            parserParams.put(ParserUtil.FIELD, column);


            //对项目名预处理
            String contextPath = BasicUtil.getContextPath();
            if (StringUtils.isNotBlank(contextPath) && "/".equalsIgnoreCase(contextPath) ){
                contextPath = "";
            }
            parserParams.putIfAbsent(ParserUtil.CONTEXT_PATH, contextPath);

            String columnListPath;
            ModelEntity contentModel = null;
            // 判断当前栏目是否有自定义模型
            if (column.getMdiyModelId() != null) {
                // 通过栏目模型编号获取自定义模型实体
                contentModel = (ModelEntity) SpringUtil.getBean(ModelBizImpl.class).getById(column.getMdiyModelId());
            }

            if (contentModel != null) {
                // 将自定义模型编号设置为key值
                parserParams.put(ParserUtil.TABLE_NAME, contentModel.getModelTableName());
            }

            int pageNo = 1;
            //文章列表页没有写文章列表标签，总数为0
            if (totalPageSize <= 0) {
                // 数据库中第一页是从开始0*size
                columnListPath = ParserUtil.buildHtmlPath(column.getCategoryPath() + File.separator + ParserUtil.INDEX, htmlDir, parserParams.get(ParserUtil.APP_DIR).toString());
                // 设置分页的起始位置
                page.setPageNo(pageNo);
                String read = ParserUtil.rendering(column.getCategoryListUrl(), parserParams);
                FileUtil.writeString(read, columnListPath, Const.UTF8);

            } else {
                // 遍历分页
                for (int i = 0; i < totalPageSize; i++) {
                    if (i == 0) {
                        // 数据库中第一页是从开始0*size
                        // 首页路径index.html
                        columnListPath = ParserUtil
                                .buildHtmlPath(column.getCategoryPath() + File.separator + ParserUtil.INDEX, htmlDir, parserParams.get(ParserUtil.APP_DIR).toString());
                    } else {
                        // 其他路径list-2.html
                        columnListPath = ParserUtil
                                .buildHtmlPath(column.getCategoryPath() + File.separator + ParserUtil.PAGE_LIST + pageNo, htmlDir, parserParams.get(ParserUtil.APP_DIR).toString());
                    }
                    // 设置分页的起始位置
                    page.setPageNo(pageNo);
                    String read = ParserUtil.rendering(column.getCategoryListUrl(), parserParams);
                    FileUtil.writeString(read, columnListPath, Const.UTF8);
                    pageNo++;
                }
            }
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    /**
     * 生成内容
     *
     * @param articleIdList 文章集合
     * @return
     * @throws IOException
     * @throws ParseException
     * @throws MalformedTemplateNameException
     * @throws TemplateNotFoundException
     */
    public static void generateBasic(List<CategoryBean> articleIdList, String htmlDir,Date datetime) {


        Map<String, Object> parserParams = new HashMap<String, Object>();
        parserParams.put(ParserUtil.IS_DO, false);
        if (BasicUtil.getWebsiteApp() != null) {
            parserParams.put(ParserUtil.APP_DIR, BasicUtil.getWebsiteApp().getAppDir());
            parserParams.put(ParserUtil.URL, BasicUtil.getWebsiteApp().getAppHostUrl());
            parserParams.put(ParserUtil.APP_ID, BasicUtil.getWebsiteApp().getAppId());
        } else {
            parserParams.put(ParserUtil.URL, BasicUtil.getUrl());
            parserParams.put(ParserUtil.APP_DIR, BasicUtil.getApp().getAppDir());
        }

        parserParams.put(ParserUtil.HTML, htmlDir);
        parserParams.put(ParserUtil.TEMPLATE,  MSProperties.upload.template);

        //对项目名预处理
        String contextPath = BasicUtil.getContextPath();
        if (StringUtils.isNotBlank(contextPath) && "/".equalsIgnoreCase(contextPath) ){
            contextPath = "";
        }
        parserParams.putIfAbsent(ParserUtil.CONTEXT_PATH, contextPath);


        Map<Object, Object> contentModelMap = new HashMap<Object, Object>();
        ModelEntity contentModel = null;
        // 记录已经生成了文章编号
        List<String> generateIds = new ArrayList<>();
        // 生成文章
        for (int artId = 0; artId < articleIdList.size(); ) {


            CategoryBean categoryBean = articleIdList.get(artId);
            String writePath = null;
            //设置分页类
            PageBean page = new PageBean();
            // 文章编号
            String articleId = categoryBean.getArticleId();
            // 文章的栏目路径
            String articleColumnPath = categoryBean.getCategoryPath();

            // 文章的模板路径
            String columnUrl = categoryBean.getCategoryUrl();
            LOG.debug("columnUrl {}",columnUrl);
            // 文章的栏目模型编号
            String columnContentModelId = null;
            if (StringUtils.isNotBlank(articleIdList.get(artId).getMdiyModelId()) && StringUtils.isNotBlank(categoryBean.getMdiyModelId())) {
                columnContentModelId = categoryBean.getMdiyModelId();
            }

            // 文章是否已经生成了，生成了就跳过
            if (generateIds.contains(articleId)) {
                artId++;
                continue;
            }

            // 判断文件是否存在，若不存在弹出返回信息
            if (!FileUtil.exist(ParserUtil.buildTemplatePath(columnUrl)) || categoryBean.getId() == null || categoryBean.getCategoryType() == null) {
                artId++;
                continue;
            }
            // 记录处理的id
            generateIds.add(articleId);
            //如果是封面就生成index.html
            if (categoryBean.getCategoryType().equals(CategoryTypeEnum.COVER.toString())) {
                writePath = ParserUtil.buildHtmlPath(articleColumnPath + File.separator + ParserUtil.INDEX, htmlDir, parserParams.get(ParserUtil.APP_DIR).toString());
            } else {
                // 组合文章路径如:html/站点id/栏目id/文章id.html
                writePath = ParserUtil.buildHtmlPath(articleColumnPath + File.separator + articleId, htmlDir, parserParams.get(ParserUtil.APP_DIR).toString());
            }


            parserParams.put(ParserUtil.COLUMN, categoryBean);


            // 判断当前栏目是否有自定义模型
            if (columnContentModelId != null) {
                // 通过当前栏目的模型编号获取，自定义模型表名
                if (contentModelMap.containsKey(columnContentModelId)) {
                    parserParams.put(ParserUtil.TABLE_NAME, contentModel.getModelTableName());
                } else {
                    // 通过栏目模型编号获取自定义模型实体
                    contentModel = (ModelEntity) SpringUtil.getBean(IModelBiz.class)
                            .getById(columnContentModelId);
                    if (null!=contentModel){
                        // 将自定义模型编号设置为key值
                        contentModelMap.put(columnContentModelId, contentModel.getModelTableName());
                        parserParams.put(ParserUtil.TABLE_NAME, contentModel.getModelTableName());
                    }
                }
            }

            parserParams.put(ParserUtil.ID, articleId);

            // 第一篇文章没有上一篇
            if (artId > 0) {
                CategoryBean preCaBean = articleIdList.get(artId - 1);
                page.setPreId(preCaBean.getArticleId());
            }

            // 最后一篇文章没有下一篇
            if (artId + 1 < articleIdList.size()) {
                CategoryBean nextCaBean = articleIdList.get(artId + 1);
                page.setNextId(nextCaBean.getArticleId());
            }

            // 文章更新时间在指定时间之前 跳过
            if (datetime != null && categoryBean.getContentUpdateDate().before(datetime)){
                artId++;
                continue;
            }

            parserParams.put(ParserUtil.PAGE, page);
            String finalWritePath = writePath;
            HashMap<String, Object> cloneMap = MapUtil.newHashMap();
            cloneMap.putAll(parserParams);
            String content = null;
            try {
                content = ParserUtil.rendering(columnUrl, cloneMap);
                FileUtil.writeString(content, finalWritePath, Const.UTF8);
            } catch (IOException e) {
                e.printStackTrace();
            }
            artId++;
        }
    }
}
