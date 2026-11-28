package cn.liuguang.app;

import com.getcapacitor.BridgeActivity;

public class MainActivity extends BridgeActivity {

    /**
     * 安卓实体/手势返回键：先在 WebView 的历史里退一步（Vue Router 的 pushState 也算一步），
     * 退无可退再交回系统（也就是退出 App）。
     *
     * Capacitor 自己不管返回键，不重写这个方法的话，在记录详情页按返回会直接退出 App，
     * 而不是回到时间轴——手机上这条太容易误触，必须补上。
     */
    @Override
    public void onBackPressed() {
        if (this.bridge != null && this.bridge.getWebView() != null && this.bridge.getWebView().canGoBack()) {
            this.bridge.getWebView().goBack();
            return;
        }
        super.onBackPressed();
    }
}
