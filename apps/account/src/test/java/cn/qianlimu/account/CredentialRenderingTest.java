package cn.qianlimu.account;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class CredentialRenderingTest {
    // 所有占位内容均为测试值。防止把对象传入普通调试日志时意外带出原始验证材料。
    private static final String SAMPLE = "private-qlm-fixture";
    private static final String CODE = "109316";

    @Test void textDoesNotIncludeEmailVerificationOrWechatSecrets() {
        for (Object value : List.of(
                new AccountController.RequestCode(SAMPLE, "login"),
                new AccountController.Login(SAMPLE, CODE, "1"),
                new ClientProfileController.Login(SAMPLE, SAMPLE, "windows", SAMPLE, SAMPLE),
                new AccountPasswords.Password(SAMPLE, SAMPLE, CODE),
                new AccountPasswords.RecoveryRequest(SAMPLE),
                new AccountPasswords.RecoveryReceipt(300, 60, SAMPLE),
                new AccountPasswords.RecoveryReset(SAMPLE, SAMPLE, CODE, SAMPLE),
                new EmailCodes.Expected(SAMPLE, SAMPLE),
                new AccountController.PasswordLogin(SAMPLE, SAMPLE, "1"),
                new AccountController.Avatar(SAMPLE, SAMPLE),
                new DeviceAuthorization.Profile(SAMPLE, SAMPLE, SAMPLE, SAMPLE, SAMPLE, SAMPLE),
                new AccountController.Bind(SAMPLE, CODE),
                new AccountController.ChangeEmail(SAMPLE, CODE, CODE),
                new AccountController.Verify(CODE),
                new AccountController.Close(CODE, SAMPLE),
                new EmailCodes.Change(SAMPLE, SAMPLE, SAMPLE),
                new WechatFlow.Start(SAMPLE, SAMPLE),
                new WechatFlow.Result(SAMPLE, WechatFlow.Outcome.VERIFY),
                new WechatProvider.Identity(SAMPLE, SAMPLE))) {
            assertThat(value.toString()).contains("已隐藏").doesNotContain(SAMPLE, CODE);
        }
    }

    @Test void ordinaryDebugOutputHidesDeviceAndAccountIdentifiers() {
        for (Object value : List.of(
                new Accounts.Session(SAMPLE, SAMPLE, "email", SAMPLE, 1, 2, false),
                new AccountController.SessionId(SAMPLE),
                new ClientSessions.Entry(SAMPLE, SAMPLE, "windows", false, 1),
                new ClientSessions.Listing(1, List.of(new ClientSessions.Entry(SAMPLE, SAMPLE, "android", true, 1))),
                new ClientSessions.Revoke(SAMPLE, SAMPLE),
                new AccountController.Rename(SAMPLE, SAMPLE),
                new AccountController.Cursor(SAMPLE, "account"),
                new AccountRecords.Page(List.of(), SAMPLE),
                new AccountRecords.Device(SAMPLE, "android", 1, 2),
                new DeviceController.Change(SAMPLE, SAMPLE, SAMPLE),
                new DeviceController.Forget(SAMPLE, SAMPLE, SAMPLE),
                new DeviceController.Remove(SAMPLE),
                new DeviceAuthorization.Request("windows", SAMPLE, SAMPLE),
                new DeviceAuthorization.Code(SAMPLE),
                new DeviceAuthorization.Poll(SAMPLE),
                new DeviceAuthorization.Review("android", SAMPLE, 2, 1, SAMPLE),
                new DeviceAuthorization.ApprovalInfo(SAMPLE, "android", SAMPLE, 1, 2))) {
            assertThat(value.toString()).contains("已隐藏").doesNotContain(SAMPLE);
        }
    }

    @Test void protocolSerializationIsIndependentOfDebugStrings() throws Exception {
        var mapper = new ObjectMapper();
        var request = new AccountController.Login(SAMPLE, CODE, "1");
        assertThat(mapper.readValue(mapper.writeValueAsBytes(request), request.getClass())).isEqualTo(request);
        var review = new DeviceAuthorization.Review("windows", "书房电脑", 2, 1, null);
        var json = mapper.readTree(mapper.writeValueAsBytes(review));
        assertThat(json.get("label").asText()).isEqualTo("书房电脑");
        assertThat(json.has("registeredLabel")).isFalse();
        assertThat(json.toString()).doesNotContain("已隐藏");
    }
}
