/**
 * @author Ligg
 * @date 2026/6/5 04:28
 */
package com.ligg.flowclient.service.impl;

import com.ligg.common.constants.Constants;
import com.ligg.common.exception.CaptchaExpiredException;
import com.ligg.common.exception.EmailSendException;
import com.ligg.common.exception.RateLimitExceededException;
import com.ligg.common.exception.VerificationCodeException;
import com.ligg.flowclient.service.EmailService;
import jakarta.mail.MessagingException;
import jakarta.mail.internet.AddressException;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMessage;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.NonNull;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.mail.MailException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Year;

@Slf4j
@Service
public class EmailServiceImpl implements EmailService {

    private static final Duration SEND_COOLDOWN = Duration.ofSeconds(60);
    private static final ClassPathResource VERIFICATION_TEMPLATE = new ClassPathResource("templates/email-verification-code.html");

    private final RedisTemplate<String, Object> redisTemplate;
    private final ObjectProvider<@NonNull JavaMailSender> mailSenderProvider;
    private final String from;

    public EmailServiceImpl(RedisTemplate<String, Object> redisTemplate,
                            ObjectProvider<@NonNull JavaMailSender> mailSenderProvider,
                            @Value("${anime-flow.email.smtp.from:}") String from) {
        this.redisTemplate = redisTemplate;
        this.mailSenderProvider = mailSenderProvider;
        this.from = from;
    }

    @Override
    public String sendEmail(String email, String code, int expireMinutes) {
        JavaMailSender mailSender = mailSenderProvider.getIfAvailable();
        if (mailSender == null || !StringUtils.hasText(from)) {
            throw new EmailSendException("发送失败，请稍后再试",
                    new IllegalStateException("SMTP 服务异常"));
        }

        try {
            InternetAddress recipient = new InternetAddress(email, true);
            if (recipient.isGroup()) {
                throw new AddressException("参数校验失败");
            }
            MimeMessage message = mailSender.createMimeMessage();
            MimeMessageHelper helper = new MimeMessageHelper(message, StandardCharsets.UTF_8.name());
            helper.setFrom(from, "AnimeFlow");
            helper.setTo(recipient);
            helper.setSubject("【AnimeFlow】邮箱验证码");
            helper.setText(renderVerificationEmail(code, expireMinutes), true);
            mailSender.send(message);
            String messageId = message.getMessageID();
            log.info("验证码邮件已提交至 SMTP 服务器，Message-ID={}", messageId);
            return messageId;
        } catch (MailException | MessagingException | IOException e) {
            throw new EmailSendException("请稍后再试", e);
        }
    }

    /**
     * 验证邮箱验证码
     */
    @Override
    public void verifyEmailCode(String email, String captcha) {
        String key = Constants.EMAIL_VERIFICATION_KEY + ':' + email;
        String code = (String) redisTemplate.opsForValue().get(key);
        if (code == null) {
            throw new CaptchaExpiredException("验证码已过期");
        }
        if (!code.equalsIgnoreCase(captcha)) {
            throw new VerificationCodeException("邮件验证码错误");
        }
        redisTemplate.delete(key);
    }

    @Override
    public void checkSendCooldown(String email) {
        String key = Constants.EMAIL_SEND_COOLDOWN_KEY + ':' + email;
        if (redisTemplate.hasKey(key)) {
            throw new RateLimitExceededException("发送过于频繁，请稍后再试");
        }
    }

    @Override
    public void markSendSuccess(String email) {
        String key = Constants.EMAIL_SEND_COOLDOWN_KEY + ':' + email;
        redisTemplate.opsForValue().set(key, "1", SEND_COOLDOWN);
    }

    private String renderVerificationEmail(String code, int expireMinutes) throws IOException {
        return VERIFICATION_TEMPLATE.getContentAsString(StandardCharsets.UTF_8)
                .replace("{{code}}", code)
                .replace("{{expireMinutes}}", String.valueOf(expireMinutes))
                .replace("{{supportWeb}}", "https://ligg.top")
                .replace("{{year}}", String.valueOf(Year.now().getValue()));
    }
}
