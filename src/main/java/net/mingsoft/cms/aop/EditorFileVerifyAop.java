/**
 * The MIT License (MIT)
 * Copyright (c) 2012-present 铭软科技(mingsoft.net)
 * Permission is hereby granted, free of charge, to any person obtaining a copy of
 * this software and associated documentation files (the "Software"), to deal in
 * the Software without restriction, including without limitation the rights to
 * use, copy, modify, merge, publish, distribute, sublicense, and/or sell copies of
 * the Software, and to permit persons to whom the Software is furnished to do so,
 * subject to the following conditions:
 * <p>
 * The above copyright notice and this permission notice shall be included in all
 * copies or substantial portions of the Software.
 * <p>
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
 * IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY, FITNESS
 * FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE AUTHORS OR
 * COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER LIABILITY, WHETHER
 * IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM, OUT OF OR IN
 * CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE SOFTWARE.
 */
package net.mingsoft.cms.aop;

import cn.hutool.core.io.FileMagicNumber;
import cn.hutool.core.lang.Validator;
import cn.hutool.core.util.IdUtil;
import cn.hutool.core.util.ObjectUtil;
import cn.hutool.core.util.StrUtil;
import net.mingsoft.base.entity.ResultData;
import net.mingsoft.base.exception.BusinessException;
import net.mingsoft.basic.aop.FileVerifyAop;
import net.mingsoft.basic.bean.UploadConfigBean;
import net.mingsoft.basic.service.LocalCacheService;
import net.mingsoft.basic.util.BasicUtil;
import net.mingsoft.basic.util.FileUtil;
import net.mingsoft.basic.util.SpringUtil;
import net.mingsoft.cms.bean.EditorStateBean;
import net.mingsoft.config.MSProperties;
import net.mingsoft.mdiy.util.ConfigUtil;
import org.apache.commons.codec.binary.Base64;
import org.apache.hc.client5.http.DnsResolver;
import org.apache.hc.client5.http.SystemDefaultDnsResolver;
import org.apache.hc.client5.http.classic.methods.HttpGet;
import org.apache.hc.client5.http.config.ConnectionConfig;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.impl.DefaultSchemePortResolver;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.client5.http.impl.io.BasicHttpClientConnectionManager;
import org.apache.hc.client5.http.ssl.DefaultClientTlsStrategy;
import org.apache.hc.client5.http.ssl.TlsSocketStrategy;
import org.apache.hc.core5.http.Header;
import org.apache.hc.core5.http.HttpEntity;
import org.apache.hc.core5.http.config.RegistryBuilder;
import org.apache.hc.core5.util.Timeout;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.aspectj.lang.annotation.Pointcut;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.multipart.MultipartFile;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.IDN;
import java.net.InetAddress;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * @author 铭软开发团队
 * @ClassName: EditorFileVerifyAop
 * @Description: 检测编辑器上传的文件是否合法
 * @date 2025年6月12日15:14:17
 * 修改说明：2026年9月17日 增加@Order注解，方便其他aop获取抓取图片缓存
 * 修改说明：2026年12月2日 抓图改用 HttpClient5 自定义 DnsResolver，修复 DNS 重绑定（TOCTOU）
 */
@Component
@Aspect
@Order(1)
public class EditorFileVerifyAop extends FileVerifyAop {

    private static final Logger LOG = LoggerFactory.getLogger(EditorFileVerifyAop.class);

    /**
     * 可抓取图片数量
     */
    private static final int CATCH_IMAGE_COUNT = 50;

    /**
     * 编辑器远程抓图黑名单（SSRF 防护）。
     *
     * <p><b>配置项：</b>{@code ms.editor.catch-image-internal-hosts}</p>
     * <p><b>用途：</b>catchimage 抓取远程图片时，禁止访问的 host / IP / 网段。</p>
     *
     * <p><b>配置规则：</b></p>
     * <ul>
     *     <li>可不配：自动使用下方 @Value 中的默认保留网段</li>
     *     <li>一旦在 yml 中显式配置，会整段覆盖默认值；自定义时请先复制默认网段，再追加业务规则</li>
     *     <li>多个规则用英文逗号分隔</li>
     * </ul>
     *
     * <p><b>支持写法：</b></p>
     * <ul>
     *     <li>域名 / 主机名：{@code img.internal.example.com}
     *         （精确匹配；也匹配子域，如 {@code a.img.internal.example.com}）</li>
     *     <li>单个 IP：{@code 10.0.0.8}、{@code 2001:db8::1}</li>
     *     <li>CIDR 网段：{@code 192.168.1.0/24}、{@code fc00::/7}</li>
     * </ul>
     *
     * <pre>
     * # application.yml 自定义示例（保留默认网段 + 追加业务黑名单）
     * ms:
     *   editor:
     *     catch-image-internal-hosts: 0.0.0.0/8,100.64.0.0/10,192.0.0.0/24,198.18.0.0/15,224.0.0.0/4,240.0.0.0/4,fc00::/7,::/128,168.63.129.16,192.168.1.0/24,img.internal.example.com
     * </pre>
     */
    @Value("${ms.editor.catch-image-internal-hosts:0.0.0.0/8,100.64.0.0/10,192.0.0.0/24,198.18.0.0/15,224.0.0.0/4,240.0.0.0/4,fc00::/7,::/128}")
    private String internalHosts;

    /**
     * 切入点
     */
    @Pointcut()
    public void uploadPointCut(){}

    /**
     * 后台上传文件的时候，将验证zip里的文件
     * @param joinPoint
     * @return
     * @throws Throwable
     */
    @Around("execution(* net.mingsoft.cms.action.EditorAction.editor(..)) ")
    public Object uploadAop(ProceedingJoinPoint joinPoint) throws Throwable {
        // 1. 获取请求操作
        String action = BasicUtil.getString("action");
        // 获取配置操作直接返回
        if (StrUtil.isBlank(action) || "config".equals(action)) {
            return joinPoint.proceed();
        }

        ResultData resultData = this.checkFiles(joinPoint, false);
        if (!resultData.isSuccess()) {
            return new EditorStateBean(false, resultData.getMsg()).toString();
        }
        return joinPoint.proceed();
    }

    /**
     * web上传文件的时候，将验证zip里的文件
     * @param joinPoint
     * @return
     * @throws Throwable
     */
    @Around("execution(* net.mingsoft.cms.action.web.EditorAction.editor(..))")
    public Object webUploadAop(ProceedingJoinPoint joinPoint) throws Throwable {
        // 1. 获取请求操作
        String action = BasicUtil.getString("action");
        // 获取配置操作直接返回
        if (StrUtil.isBlank(action) || "config".equals(action)) {
            return joinPoint.proceed();
        }

        ResultData resultData = this.checkFiles(joinPoint, true);
        if (!resultData.isSuccess()) {
            return new EditorStateBean(false, resultData.getMsg()).toString();
        }
        return joinPoint.proceed();
    }

    /**
     * 校验编辑器上传的文件合法性
     * <p>根据 action 类型处理不同的上传场景：</p>
     * <ul>
     *     <li>uploadscrawl: 处理涂鸦 base64 数据</li>
     *     <li>uploadimage/uploadvideo/uploadfile: 处理常规文件上传</li>
     *     <li>catchimage: 处理远程图片抓取，包含安全校验和大小限制</li>
     * </ul>
     *
     * @param pjp 切点连接点，用于获取方法参数
     * @param web 是否为前端上传（影响文件大小限制配置及缓存策略）
     * @return 校验结果，成功返回 success，失败返回对应的错误信息
     * @throws Exception 处理过程中的异常
     */
    private ResultData checkFiles(ProceedingJoinPoint pjp, boolean web) throws Exception {
        // 1. 获取请求操作
        String action = BasicUtil.getString("action");

        MultipartFile file = null;
        UploadConfigBean bean = new UploadConfigBean();
        // 判断当前编辑器什么操作
        switch (action) {
            case "uploadscrawl":
                // 上传涂鸦文件
                String base64 = SpringUtil.getRequest().getParameter("upfile");
                byte[] bytes = Base64.decodeBase64(base64);
                // 尝试从流中获取后缀地址

                file = FileUtil.bytesToMultipartFile(bytes, "png");
                if (ObjectUtil.isNull(file)) {
                    LOG.debug("上传涂鸦文件时，为获取到文件");
                    break;
                }
                bean.setFile(file);
                return super.prepareUpload(bean, web);
            case "uploadimage":
            case "uploadvideo":
            case "uploadfile":
                // 上传文件
                Object[] args = pjp.getArgs();
                // TODO: 2025/6/12 通过getType无法获取file文件信息，所以改成这个方法获取文件信息
                for (Object arg : args) {
                    if (arg instanceof MultipartFile) {
                        file = (MultipartFile) arg;
                    }
                }
                if (file == null) {
                    LOG.debug("未获取到文件，请检查文件是否正常");
                    break;
                }
                bean = new UploadConfigBean();
                bean.setFile(file);
                return super.prepareUpload(bean, web);
            case "catchimage":
                // 抓取网络图片到本地
                String[] urls = SpringUtil.getRequest().getParameterValues("source[]");
                if (urls == null || urls.length == 0) {
                    break;
                }
                if (urls.length > CATCH_IMAGE_COUNT) {
                    LOG.debug("抓取图片数量超出限制");
                    break;
                }
                LocalCacheService localCacheService = new LocalCacheService();
                List<String> catchImageUrls = new ArrayList<>();
                long maxSize = getCatchImageMaxSize(web);
                for (String url : urls) {
                    // 不跟随重定向；先按 Content-Length 判断是否下载（超限/重定向会抛 BusinessException）
                    byte[] remoteBytes = null;
                    try {
                        remoteBytes = download(url, maxSize);
                    } catch (BusinessException e) {
                        LOG.debug("抓取图片失败，{}", e.getMsg());
                        // 抓取图片失败，清除缓存中数据
                        clearFileCache(catchImageUrls, localCacheService);
                        return ResultData.build().error(e.getMsg());
                    }
                    if (remoteBytes == null) {
                        LOG.debug("抓取图片失败，文件为空");
                        clearFileCache(catchImageUrls, localCacheService);
                        return ResultData.build().error("抓取图片失败，文件为空");
                    }

                    // 不依赖外部名称，直接通过流获取文件类型，魔术头为null直接返回错误信息
                    FileMagicNumber fileMagicNumber = FileMagicNumber.getMagicNumber(remoteBytes);
                    if (fileMagicNumber == null || StrUtil.isBlank(fileMagicNumber.getExtension())) {
                        LOG.debug("抓取图片失败，无法获取文件类型，{}", url);
                        clearFileCache(catchImageUrls, localCacheService);
                        return ResultData.build().error("抓取图片失败，无法获取文件类型");
                    }
                    // 校验是否为图片类型
                    String mimeType = fileMagicNumber.getMimeType();
                    if (StrUtil.isBlank(mimeType) || !mimeType.startsWith("image/")) {
                        LOG.debug("抓取图片失败，非图片类型：{}", mimeType);
                        clearFileCache(catchImageUrls, localCacheService);
                        return ResultData.build().error("抓取图片失败，非图片类型");
                    }
                    String fileName = IdUtil.getSnowflakeNextIdStr() + "." + fileMagicNumber.getExtension();

                    // 转成multipartFile对象方便组装成上传bean
                    file = FileUtil.bytesToMultipartFile(remoteBytes, fileName, mimeType);
                    bean = new UploadConfigBean();
                    bean.setFile(file);
                    bean.setFileName(file.getOriginalFilename());
                    bean.setFileSize(file.getSize());
                    ResultData resultData = super.prepareUpload(bean, web);
                    // 只要有一张抓取图片有问题，就返回错误信息
                    if (!resultData.isSuccess()) {
                        // 抓取图片失败，清除缓存中数据
                        clearFileCache(catchImageUrls, localCacheService);
                        return resultData;
                    }
                    // 抓取网络图片使用本地缓存
                    localCacheService.put(url, bean);
                    catchImageUrls.add(url);
                }
                break;
            default:
                break;
        }
        return ResultData.build().success();
    }

    /**
     * 获取抓图允许的最大字节数，与编辑器上传配置保持一致
     */
    private long getCatchImageMaxSize(boolean web) {
        if (web) {
            return ConfigUtil.getLong("文件上传配置", "webFileSize", MSProperties.upload.multipart.maxFileSize) * 1024;
        }
        return ConfigUtil.getLong("文件上传配置", "imageSize", MSProperties.upload.multipart.maxFileSize) * 1024;
    }

    /**
     * 下载远程文件（HttpClient5 + 自定义 DnsResolver，防 DNS 重绑定 / TOCTOU）。
     *
     * <p>关键安全点：</p>
     * <ul>
     *     <li>建连时的 DNS 由自定义 {@link DnsResolver} 完成——解析后立即校验全部 IP，
     *         客户端直接使用本次返回的地址建连，不会再查一次 DNS</li>
     *     <li>请求 URL 仍为原域名，HTTPS 的 Host / SNI / 证书校验不受影响</li>
     *     <li>使用 {@link BasicHttpClientConnectionManager} 且禁止连接复用：
     *         DnsResolver 只在新建连接时生效，池化复用的旧连接不会再次走安全校验，
     *         因此抓图下载不做连接池复用，保证每次请求都重新解析并校验</li>
     * </ul>
     *
     * <p>下载限制：</p>
     * <ul>
     *     <li>1. 不跟随 HTTP 重定向</li>
     *     <li>2. 必须返回 2xx 状态码</li>
     *     <li>3. 必须存在有效的 Content-Length</li>
     *     <li>4. Content-Length 不得超过最大文件大小</li>
     *     <li>5. 实际读取数据时再次限制文件大小，防止 Content-Length 不准确</li>
     * </ul>
     *
     * @param url          远程文件地址
     * @param maxSizeBytes 最大文件大小，单位：字节
     * @return 文件字节数组，下载失败返回 null
     */
    private byte[] download(String url, long maxSizeBytes) {
        validateCatchImageUrl(url);

        // 自定义 DNS：解析 + 内网校验在同一次完成，返回的地址即建连地址
        DnsResolver dnsResolver = new DnsResolver() {
            @Override
            public InetAddress[] resolve(String host) throws UnknownHostException {
                // HttpClient 传入的是请求 URL 中的原始 host，这里再规范化一次
                String normalizedHost = normalizeHost(host);
                InetAddress[] addresses = SystemDefaultDnsResolver.INSTANCE.resolve(normalizedHost);
                if (addresses == null || addresses.length == 0) {
                    throw new UnknownHostException("无法解析主机：" + normalizedHost);
                }
                for (InetAddress address : addresses) {
                    if (isBlockedAddress(normalizedHost, address)) {
                        throw new UnknownHostException("禁止访问的地址：" + address.getHostAddress());
                    }
                }
                return addresses;
            }

            @Override
            public String resolveCanonicalHostname(String host) throws UnknownHostException {
                return SystemDefaultDnsResolver.INSTANCE.resolveCanonicalHostname(normalizeHost(host));
            }
        };

        RequestConfig requestConfig = RequestConfig.custom()
                .setConnectionRequestTimeout(Timeout.ofSeconds(10))
                .setResponseTimeout(Timeout.ofSeconds(10))
                .build();

        // 单连接、不池化：避免复用未再次经 DnsResolver 校验的旧连接
        BasicHttpClientConnectionManager connectionManager = BasicHttpClientConnectionManager.create(
                DefaultSchemePortResolver.INSTANCE,
                dnsResolver,
                RegistryBuilder.<TlsSocketStrategy>create()
                        .register("https", DefaultClientTlsStrategy.createDefault())
                        .build(),
                null);
        connectionManager.setConnectionConfig(ConnectionConfig.custom()
                .setConnectTimeout(Timeout.ofSeconds(10))
                .build());

        try (CloseableHttpClient httpClient = HttpClients.custom()
                .setConnectionManager(connectionManager)
                // 禁止连接复用，确保每次请求都新建连接并重新走 DnsResolver
                .setConnectionReuseStrategy((request, response, context) -> false)
                // 禁止自动跟随重定向，避免跳到未校验地址
                .disableRedirectHandling()
                .setDefaultRequestConfig(requestConfig)
                .build()) {

            HttpGet httpGet = new HttpGet(url.trim());
            return httpClient.execute(httpGet, response -> {
                int status = response.getCode();

                // 3xx：不跟随重定向，直接拒绝
                if (status >= 300 && status < 400) {
                    throw new BusinessException("远程地址存在重定向，禁止抓取");
                }

                // 非 2xx 响应
                if (status < 200 || status >= 300) {
                    LOG.debug("远程文件响应异常，status={} url={}", status, url);
                    return null;
                }

                // 1. 获取 Content-Length
                Header lengthHeader = response.getFirstHeader("Content-Length");
                if (lengthHeader == null || StrUtil.isBlank(lengthHeader.getValue())) {
                    throw new BusinessException("无法获取远程文件大小，禁止抓取");
                }
                long contentLength;
                try {
                    contentLength = Long.parseLong(lengthHeader.getValue().trim());
                } catch (NumberFormatException e) {
                    throw new BusinessException("远程文件大小异常，禁止抓取");
                }
                // 2. 文件大小必须大于 0
                if (contentLength <= 0) {
                    throw new BusinessException("远程文件大小异常，禁止抓取");
                }
                // 3. Content-Length 预检查
                if (contentLength > maxSizeBytes) {
                    throw new BusinessException("远程文件超过允许大小，禁止抓取");
                }

                HttpEntity entity = response.getEntity();
                if (entity == null) {
                    return null;
                }
                // 4. 流式读取，防止一次性加载超大文件
                try (InputStream inputStream = entity.getContent();
                     ByteArrayOutputStream outputStream = new ByteArrayOutputStream((int) Math.min(contentLength, 64 * 1024))) {

                    byte[] buffer = new byte[8192];
                    long totalSize = 0;
                    int len;
                    while ((len = inputStream.read(buffer)) != -1) {
                        totalSize += len;
                        // 防止实际文件大小超过限制
                        // 即使 Content-Length 不准确，也不会无限读取
                        if (totalSize > maxSizeBytes) {
                            throw new BusinessException("远程文件超过允许大小，禁止抓取");
                        }
                        outputStream.write(buffer, 0, len);
                    }
                    // 实际读取到 0 字节
                    if (totalSize <= 0) {
                        return null;
                    }
                    return outputStream.toByteArray();
                }
            });
        } catch (BusinessException e) {
            throw e;
        } catch (Exception e) {
            // 响应回调里抛出的业务异常可能被包装，按异常链还原
            Throwable current = e;
            while (current != null) {
                if (current instanceof BusinessException) {
                    throw (BusinessException) current;
                }
                if (current instanceof UnknownHostException) {
                    String message = current.getMessage();
                    if (StrUtil.contains(message, "禁止访问的地址")) {
                        LOG.warn("禁止访问内网地址，请检查远程地址：{}", url);
                        throw new BusinessException("禁止访问内网地址，请检查远程地址");
                    }
                    if (StrUtil.contains(message, "主机名非法") || StrUtil.contains(message, "主机名为空")) {
                        throw new BusinessException("远程地址主机名非法，请检查图片地址");
                    }
                    if (StrUtil.contains(message, "无法解析主机")) {
                        throw new BusinessException("远程地址无法解析，请检查图片地址");
                    }
                }
                current = current.getCause();
            }
            LOG.debug("下载远程文件失败，地址：{}", url, e);
            return null;
        }
    }

    /**
     * 校验远程抓图 URL（SSRF 基础校验）
     *
     * <p>检查内容：</p>
     * <ul>
     *     <li>1. URL 非空且格式合法</li>
     *     <li>2. 协议仅允许 HTTP / HTTPS</li>
     *     <li>3. 禁止携带 userinfo（如 {@code http://user:pass@host/...}），避免凭据走私/绕过</li>
     *     <li>4. Host 必须存在，且不能是内网 / 保留地址 / 配置黑名单中的目标
     *         （详见 {@link #isInternalHost(String)}）</li>
     * </ul>
     *
     * @param url 远程图片地址
     */
    private void validateCatchImageUrl(String url) {
        if (StrUtil.isBlank(url)) {
            throw new BusinessException("远程抓取图片地址不能为空");
        }

        try {
            URI uri = new URI(url.trim());

            // 1. 协议限制：仅允许 http / https，禁止 file、gopher、dict 等
            String protocol = uri.getScheme();
            if (!"http".equalsIgnoreCase(protocol) && !"https".equalsIgnoreCase(protocol)) {
                LOG.warn("协议错误，请检查远程地址协议：{}", url);
                throw new BusinessException("远程地址协议错误，仅支持 HTTP/HTTPS");
            }

            // 2. 禁止 userinfo，例如：http://user:pass@example.com/test.jpg
            if (StrUtil.isNotBlank(uri.getUserInfo())) {
                LOG.warn("远程地址禁止携带用户信息：{}", url);
                throw new BusinessException("远程地址禁止携带用户信息");
            }

            // 3. 必须能解析出有效 Host，并做 IDN / 末尾点规范化（只在此入口规范化一次）
            if (StrUtil.isBlank(uri.getHost())) {
                LOG.warn("远程地址缺少有效主机：{}", url);
                throw new BusinessException("远程地址缺少有效主机");
            }
            String host = normalizeHost(uri.getHost());

            // 4. 内网 / 保留地址 / 用户黑名单一律禁止（不放行）
            if (isInternalHost(host)) {
                LOG.warn("禁止访问内网地址，请检查远程地址：{}", url);
                throw new BusinessException("禁止访问内网地址，请检查远程地址");
            }
        } catch (URISyntaxException e) {
            LOG.debug("远程地址格式错误：{}", url);
            throw new BusinessException("远程地址格式错误，请检查图片地址");
        } catch (IllegalArgumentException e) {
            // IDN 规范化失败（非法域名）
            LOG.warn("远程地址主机名非法：{}", url);
            throw new BusinessException("远程地址主机名非法，请检查图片地址");
        }
    }

    /**
     * 规范化主机名，避免 IDN / 末尾点绕过黑名单。
     *
     * <ul>
     *     <li>去掉首尾空白</li>
     *     <li>去掉末尾根域点：{@code example.com.} → {@code example.com}</li>
     *     <li>非 IP 时经 {@link IDN#toASCII(String, int)} 转为 Punycode ASCII</li>
     *     <li>统一小写，保证与配置规则比较一致</li>
     * </ul>
     *
     * @param host 原始主机名或 IP
     * @return 规范化后的非空主机名
     * @throws IllegalArgumentException 主机名为空或无法按 IDN/STD3 规则规范化时抛出
     */
    private String normalizeHost(String host) {
        if (StrUtil.isBlank(host)) {
            throw new IllegalArgumentException("主机名为空");
        }
        String normalized = host.trim();
        // 去掉末尾根域名点（可连续多个）
        while (normalized.endsWith(".") && normalized.length() > 1) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        if (StrUtil.isBlank(normalized) || ".".equals(normalized)) {
            throw new IllegalArgumentException("主机名为空");
        }
        // IP 字面量不做 IDN，仅统一小写（IPv6）
        if (Validator.isIpv4(normalized) || Validator.isIpv6(normalized)) {
            return normalized.toLowerCase(Locale.ROOT);
        }
        return IDN.toASCII(normalized, IDN.USE_STD3_ASCII_RULES).toLowerCase(Locale.ROOT);
    }

    /**
     * 判断已规范化的 host 是否为禁止访问的内网或高风险地址（黑名单策略，命中即拦截，不放行）。
     *
     * <p>处理流程：对每个 DNS 解析结果统一判定。
     * 任一解析地址命中即视为危险（防止 DNS 返回多个 A/AAAA 时部分绕过）。</p>
     *
     * <p>判定顺序：</p>
     * <ol>
     *     <li>JDK 内置：回环、链路本地、站点本地（如 10/8、172.16/12、192.168/16）、
     *         任意本地、组播</li>
     *     <li>配置黑名单 {@link #internalHosts}（默认含特殊保留网段；支持域名 / IP / CIDR）</li>
     * </ol>
     *
     * <p>安全策略：DNS 无结果、DNS 解析失败时均按风险地址处理（返回 true）。</p>
     * <p>说明：下载建连阶段还会由 HttpClient5 {@link DnsResolver} 再校验一次并钉死解析结果，
     * 此处用于 URL 预检，尽快拒绝明显非法地址。入参应为 {@link #normalizeHost(String)} 的结果。</p>
     *
     * @param host 已规范化的主机名或 IP
     * @return true 表示应禁止访问；false 表示未命中黑名单规则
     */
    private boolean isInternalHost(String host) {
        try {
            // 解析全部地址，避免仅检查第一个 IP 被其余内网地址绕过
            InetAddress[] addresses = InetAddress.getAllByName(host);
            if (addresses.length == 0) {
                return true;
            }
            for (InetAddress address : addresses) {
                if (isBlockedAddress(host, address)) {
                    return true;
                }
            }
            return false;
        } catch (UnknownHostException e) {
            // DNS 无法解析时拒绝，避免异常路径被利用
            return true;
        }
    }

    /**
     * 判断单个解析地址是否应拦截。
     *
     * <ol>
     *     <li>JDK：回环 / 链路本地 / 站点本地 / 任意本地 / 组播
     *         （127.0.0.0/8、::1、169.254.0.0/16、fe80::/10、10/8、172.16/12、192.168/16 等）</li>
     *     <li>配置黑名单 {@link #internalHosts}（默认含特殊保留网段）</li>
     * </ol>
     *
     * @param host 已规范化的主机名（用于域名黑名单匹配）
     */
    private boolean isBlockedAddress(String host, InetAddress address) {
        // 1. JDK 常见内网 / 特殊地址
        if (address.isLoopbackAddress()
                || address.isLinkLocalAddress()
                || address.isSiteLocalAddress()
                || address.isAnyLocalAddress()
                || address.isMulticastAddress()) {
            return true;
        }
        // 2. 配置黑名单（默认含特殊保留网段；yml 显式配置会整段覆盖默认值）
        return matchConfiguredInternalRule(host, address);
    }

    /**
     * 匹配配置黑名单规则（{@code ms.editor.catch-image-internal-hosts}）。
     *
     * <p>按单条规则类型分别处理：</p>
     * <ul>
     *     <li>含 {@code /}：按 CIDR 匹配解析后的地址（IPv4/IPv6）</li>
     *     <li>IPv4/IPv6 字面量：与解析后的地址精确比较</li>
     *     <li>其他：按域名/主机名匹配（忽略大小写；支持子域，
     *         如规则 {@code example.com} 可匹配 {@code a.example.com}）</li>
     * </ul>
     *
     * <p>注意：IP 规则必须先做字面量校验，避免域名被
     * {@link InetAddress#getByName(String)} 解析后跳过主机名分支。
     * {@code host} 须为已规范化主机名，仅对配置中的域名规则再做规范化。</p>
     *
     * @param host    已规范化的 host（用于域名规则）
     * @param address 已解析的地址（用于 IP / CIDR 规则）
     * @return true 表示命中配置黑名单
     */
    private boolean matchConfiguredInternalRule(String host, InetAddress address) {
        if (StrUtil.isBlank(internalHosts)) {
            return false;
        }
        byte[] addressBytes = address.getAddress();
        for (String rule : StrUtil.splitTrim(internalHosts, ',')) {
            if (StrUtil.isBlank(rule)) {
                continue;
            }
            // CIDR 网段，例如：192.168.1.0/24、fc00::/7
            if (rule.contains("/")) {
                if (isAddressInCidr(addressBytes, rule)) {
                    return true;
                }
                continue;
            }
            // 单个 IP 字面量；非字面量则交给后面的域名分支
            if (Validator.isIpv4(rule) || Validator.isIpv6(rule)) {
                try {
                    if (address.equals(InetAddress.getByName(rule))) {
                        return true;
                    }
                } catch (UnknownHostException ignored) {
                    LOG.warn("非法 IP 配置：{}", rule);
                    // 非法 IP 配置直接跳过
                }
                continue;
            }
            // 域名规则需要规范化后再与已规范化的 host 比较
            String normalizedRule = normalizeHost(rule);
            if (host.equals(normalizedRule) || host.endsWith("." + normalizedRule)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 判断地址字节是否落在指定 CIDR 网段内（同时支持 IPv4 / IPv6）。
     *
     * <p>算法：按前缀长度比较网络号。</p>
     * <ul>
     *     <li>先比较完整字节</li>
     *     <li>剩余不足 1 字节的比特再用掩码比较</li>
     * </ul>
     *
     * <p>约束：地址族必须一致（IPv4 规则不能匹配 IPv6 地址，反之亦然）；
     * 前缀长度超出地址位宽、CIDR 格式非法时返回 false。</p>
     *
     * @param address 待检测地址的字节数组（{@link InetAddress#getAddress()}）
     * @param cidr    CIDR 字符串，如 {@code 192.168.1.0/24}、{@code fc00::/7}
     * @return true 表示地址属于该网段
     */
    private boolean isAddressInCidr(byte[] address, String cidr) {
        int slashIndex = cidr.indexOf('/');
        if (slashIndex <= 0 || slashIndex == cidr.length() - 1) {
            return false;
        }
        try {
            int prefixLength = Integer.parseInt(cidr.substring(slashIndex + 1).trim());
            byte[] network = InetAddress.getByName(cidr.substring(0, slashIndex).trim()).getAddress();
            // IPv4 / IPv6 长度不一致时不匹配
            if (network.length != address.length) {
                return false;
            }
            int maxPrefix = network.length * 8;
            if (prefixLength < 0 || prefixLength > maxPrefix) {
                return false;
            }
            int fullBytes = prefixLength / 8;
            int remainBits = prefixLength % 8;
            // 完整字节必须相等
            for (int i = 0; i < fullBytes; i++) {
                if (address[i] != network[i]) {
                    return false;
                }
            }
            if (remainBits == 0) {
                return true;
            }
            // 比较前缀剩余比特
            int mask = 0xFF << (8 - remainBits);
            return (address[fullBytes] & mask) == (network[fullBytes] & mask);
        } catch (Exception e) {
            LOG.debug("无效的 CIDR 配置：{}", cidr);
            return false;
        }
    }

    /**
     * 清理文件缓存
     * @param catchImageUrls 抓取图片urls
     * @param localCacheService 缓存服务
     */
    private void clearFileCache(List<String> catchImageUrls, LocalCacheService localCacheService) {
        for (String catchImageUrl : catchImageUrls) {
            localCacheService.remove(catchImageUrl);
        }
    }

}
