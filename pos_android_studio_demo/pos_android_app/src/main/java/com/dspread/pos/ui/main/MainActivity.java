package com.dspread.pos.ui.main;

import android.app.KeyguardManager;
import android.content.Context;
import android.content.pm.ActivityInfo;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.view.KeyEvent;
import android.view.View;
import android.widget.ImageView;

import com.dspread.pos.cdcserial.CDCSerialManager;
import com.dspread.pos.common.manager.FragmentCacheManager;
import com.dspread.pos.dualScreen.manager.ViceScreenManager;
import com.dspread.pos.posAPI.POSManager;
import com.dspread.pos.ui.home.HomeFragment;
import com.dspread.pos.ui.transaction.SerachKeyboardUtils;
import com.dspread.pos.upgrade.CustomUpgradeCallback;
import com.dspread.pos.utils.DeviceModelUtils;
import com.dspread.pos.utils.Mydialog;
import com.dspread.pos.utils.PaymentFlowState;
import com.dspread.pos.utils.TRACE;
import com.dspread.pos_android_app.BR;
import com.dspread.pos_android_app.R;
import com.dspread.pos_android_app.databinding.ActivityMainBinding;
import com.google.android.material.navigation.NavigationView;
import com.posthog.PostHog;
import com.tencent.upgrade.core.UpgradeManager;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import androidx.annotation.Nullable;
import androidx.appcompat.app.ActionBarDrawerToggle;
import androidx.appcompat.widget.Toolbar;
import androidx.drawerlayout.widget.DrawerLayout;
import androidx.fragment.app.Fragment;
import androidx.lifecycle.Observer;
import androidx.lifecycle.ViewModelProvider;
import androidx.viewpager2.widget.ViewPager2;
import me.goldze.mvvmhabit.base.BaseActivity;
import me.goldze.mvvmhabit.utils.SPUtils;

public class MainActivity extends BaseActivity<ActivityMainBinding, MainViewModel> {

    private final ExecutorService backgroundExecutor = Executors.newSingleThreadExecutor();

    public void setToolbarTitle(String title) {
        if (toolbar != null) {
            toolbar.setTitle(title);
        }
    }

    DrawerLayout drawerLayout;
    NavigationView navigationView;
    Toolbar toolbar;
    ActionBarDrawerToggle toggle;
    private HomeFragment homeFragment;

    // ViewPager2 and Adapter
    private ViewPager2 viewPager;
    private MainFragmentAdapter mainFragmentAdapter;
    private boolean isShowingExitDialog = false;

    @Override
    public void initParam() {
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR);
        setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
    }

    @Override
    public int initContentView(Bundle bundle) {
        return R.layout.activity_main;
    }

    @Override
    public int initVariableId() {
        return BR.viewModel;
    }

    @Override
    protected void onResume() {
        super.onResume();
        // MainActivity is visible again: external CDC amounts are allowed.
        PaymentFlowState.onScreenStopped();
    }

    @Override
    protected void onPause() {
        super.onPause();
        // Another screen (payment, detail, etc.) is on top: keep external USB
        // amounts from interrupting the in-progress business flow.
        PaymentFlowState.onScreenStarted();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        // 切回 HomeFragment
        if (viewModel != null) {
            TRACE.d("App started, 1");
            viewModel.handleNavigationItemClick(R.id.nav_home);
        } else if (viewPager != null) {
            TRACE.d("App started, 2");
            viewPager.setCurrentItem(MainFragmentAdapter.FRAGMENT_HOME, false);
            updateNavigationMenuSelection(MainFragmentAdapter.FRAGMENT_HOME);
        }
        // 重新执行 HomeFragment.initData 中的副屏初始化(D80)
        if (DeviceModelUtils.isD80()) {
            TRACE.d("App started, 3");
            ViceScreenManager viceScreenManager = ViceScreenManager.getInstance(getApplication());
            viceScreenManager.showDefaultView();
        }
    }

    @Override
    public void initData() {
        super.initData();
        // Reset update dialog shown flag on app start
        SPUtils.getInstance().put("update_dialog_shown", false);
        TRACE.d("App started, update dialog shown flag reset");
        
        drawerLayout = binding.drawerLayout;
        navigationView = binding.navView;

        // Null check for navigationView and its children
        if (navigationView != null) {
            navigationView.setItemIconTintList(null);
            View headerView = navigationView.getHeaderView(0);
            if (headerView != null) {
                ImageView closeImage = headerView.findViewById(R.id.image_black);
                if (closeImage != null && viewModel != null) {
                    closeImage.setOnClickListener(v -> viewModel.closeDrawer());
                }
            }
            navigationView.bringToFront();
        }

        toolbar = binding.toolbar;
        if (toolbar != null) {
            setSupportActionBar(toolbar);
        }

        toggle = new ActionBarDrawerToggle(this, drawerLayout, toolbar, R.string.navigation_drawer_open, R.string.navigation_drawer_close);
        if (drawerLayout != null) {
            drawerLayout.addDrawerListener(toggle);
        }
        toggle.syncState();

        // Initialize ViewPager2 and Adapter with null check
        viewPager = binding.navHostFragment;
        if (viewPager != null) {
            mainFragmentAdapter = new MainFragmentAdapter(this);
            viewPager.setAdapter(mainFragmentAdapter);
            // Set offscreen limit to 2 to preload adjacent fragments
            viewPager.setOffscreenPageLimit(2);
            viewPager.setUserInputEnabled(false); // Disable user swiping because we use navigation menu to switch fragments

            // Add page change callback to sync navigation menu selection
            viewPager.registerOnPageChangeCallback(new ViewPager2.OnPageChangeCallback() {
                @Override
                public void onPageSelected(int position) {
                    super.onPageSelected(position);
                    TRACE.d("ViewPager2 page changed to position: " + position);
                    // Update navigation menu selected state based on current page
                    updateNavigationMenuSelection(position);
                }
            });

            // Pass ViewPager2 to ViewModel with null check
            if (viewModel != null) {
                viewModel.setViewPager(viewPager, mainFragmentAdapter);
            }
            // Default show HomeFragment (position 0)
            viewPager.setCurrentItem(MainFragmentAdapter.FRAGMENT_HOME, false);
            // Manually trigger the initial selection update
            updateNavigationMenuSelection(MainFragmentAdapter.FRAGMENT_HOME);
        } else {
            TRACE.e("ViewPager2 is null, cannot initialize fragments");
        }

        // Delay non-critical operations to background
        backgroundExecutor.execute(() -> {
            Map<String, Object> props = new HashMap<>();
            props.put("name", Build.MODEL);
            props.put("login_time", System.currentTimeMillis());
            // 关键：调用 identify
            PostHog.Companion.identify(Build.MODEL, props, null);
            //shiply update app
            UpgradeManager.getInstance().checkUpgrade(false, null, new CustomUpgradeCallback(this));
        });

        // Register the CDC serial amount callback: amounts sent by an external
        // peripheral are applied to the Sale screen, which auto-triggers next.
        CDCSerialManager.getInstance().setListener(this::onExternalAmount);
    }

    /**
     * Main-thread callback from the CDC serial manager. Switches back to the
     * Sale (Home) page and applies the external amount. Ignored while another
     * screen (payment flow, etc.) is active.
     */
    private void onExternalAmount(long amountCents) {
        dismissKeyguardIfLocked();
        if (PaymentFlowState.isActive()) {
            TRACE.i("CDC amount ignored while payment flow is active: " + amountCents);
            return;
        }
        viewModel.handleNavigationItemClick(R.id.nav_home);
        HomeFragment homeFragment = findHomeFragment();
        if (homeFragment != null) {
            homeFragment.applyExternalAmount(amountCents);
        } else {
            TRACE.w("CDC amount dropped, Sale fragment not ready: " + amountCents);
        }
    }

    /**
     * The CDC manager wakes the screen when data arrives while it is off; if
     * the device shows a lock screen, dismiss it so the Sale screen is usable.
     */
    private void dismissKeyguardIfLocked() {
        KeyguardManager keyguardManager = (KeyguardManager) getSystemService(Context.KEYGUARD_SERVICE);
        if (keyguardManager != null && keyguardManager.isKeyguardLocked()
                && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            keyguardManager.requestDismissKeyguard(this, null);
        }
    }

    private HomeFragment findHomeFragment() {
        Fragment fragment = getSupportFragmentManager()
                .findFragmentByTag("f" + MainFragmentAdapter.FRAGMENT_HOME);
        return fragment instanceof HomeFragment ? (HomeFragment) fragment : null;
    }

    @Override
    public MainViewModel initViewModel() {
        MainViewModelFactory factory = new MainViewModelFactory(getApplication(), this);
        return new ViewModelProvider(this, factory).get(MainViewModel.class);
    }

    @Override
    public void initViewObservable() {
        super.initViewObservable();
        // observe Fragment have been changed
        viewModel.fragmentChangeEvent.observe(this, new Observer<Integer>() {
            @Override
            public void onChanged(@Nullable Integer fragmentIndex) {
                if (drawerLayout != null) {
                    drawerLayout.close();
                }
            }
        });
        viewModel.changeDrawerLayout.observe(this, new Observer<View>() {
            @Override
            public void onChanged(View drawerView) {
//                String packageVersionName = DevUtils.getPackageVersionName(MainActivity.this, "com.dspread.pos_android_app");
//                tvAppVersion.setText(getString(R.string.app_version) + packageVersionName);
                SerachKeyboardUtils.hideKeyboard(MainActivity.this);
                checkUpdate();
            }
        });

        viewModel.closeDrawerCommand.observe(this, unused -> {
            if (drawerLayout != null) {
                drawerLayout.close();
            }
        });

    }

    private void checkUpdate() {
        boolean dialogShown = SPUtils.getInstance().getBoolean("update_dialog_shown", false);
        if (!dialogShown) {
            UpgradeManager.getInstance().checkUpgrade(true, null, new CustomUpgradeCallback(this));
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        TRACE.i("main is onDestroy");
        // Pair with onPause so a destroyed MainActivity never leaves a stale
        // count behind (external CDC amounts keep working after app exit).
        PaymentFlowState.onScreenStopped();
        CDCSerialManager.getInstance().setListener(null);
        // Clear ViewModel resources to avoid memory leaks
        if (viewModel != null) {
            viewModel.clearResources();
        }
        if (POSManager.getInstance() != null) {
            POSManager.getInstance().close();
        }
        SPUtils.getInstance().put("isConnected", false);
        SPUtils.getInstance().put("device_type", "");
        SPUtils.getInstance().put("bluetoothName", "");
        SPUtils.getInstance().put("bluetoothAddress", "");
        SPUtils.getInstance().put("isSelectUartSuccess", false);
        SPUtils.getInstance().put("isSelectUsbSuccess", false);

        // Clear ViewPager2 and Adapter resources
        if (mainFragmentAdapter != null) {
            mainFragmentAdapter = null;
        }
        if (viewPager != null) {
            viewPager = null;
        }
        // Shutdown background executor
        backgroundExecutor.shutdown();
        ViceScreenManager viceScreenManager = ViceScreenManager.getInstance(getApplication());
        if(viceScreenManager.getPowerOnStatus() == 1){
            viceScreenManager.power(false);
        }
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        int action = event.getAction();
        int keyCode = event.getKeyCode();
        if (keyCode == KeyEvent.KEYCODE_BACK) {
            if (action == KeyEvent.ACTION_UP) {
                // Set toolbar title with null check
                if (toolbar != null) {
                    toolbar.setTitle(getString(R.string.menu_payment));
                }

                // Close drawer with null checks
                if (drawerLayout != null && navigationView != null && drawerLayout.isDrawerOpen(navigationView)) {
                    drawerLayout.close();
                    return true;
                }

                // Get current fragment from ViewPager2 with null check
                if (viewPager == null) {
                    TRACE.w("ViewPager2 is null in dispatchKeyEvent");
                    return super.dispatchKeyEvent(event);
                }
                Fragment currentFragment = getSupportFragmentManager().findFragmentByTag("f" + viewPager.getCurrentItem());

                if (currentFragment instanceof HomeFragment) {
                    // Only exit when current fragment is HomeFragment
                    FragmentCacheManager.getInstance().clearCache();
                    TRACE.d("back run from HomeFragment");
                    exit();
                } else {
                    // Navigate back to HomeFragment if current fragment is not HomeFragment
                    TRACE.d("back run from other fragment, navigating to HomeFragment");
                    if (viewModel != null) {
                        viewModel.handleNavigationItemClick(R.id.nav_home);
                    } else {
                        TRACE.e("ViewModel is null, cannot navigate to home");
                    }
                }
            }
            return true;
        } else {
            if (action == KeyEvent.ACTION_UP) {
                // Get current fragment from ViewPager2 with null check
                if (viewPager == null) {
                    return super.dispatchKeyEvent(event);
                }
                Fragment currentFragment = getSupportFragmentManager().findFragmentByTag("f" + viewPager.getCurrentItem());
                if (currentFragment instanceof HomeFragment) {
                    homeFragment = (HomeFragment) currentFragment;
                    if (homeFragment != null) {
                        return homeFragment.onKeyDown(keyCode, event);
                    }
                }
                return false;
            }

            return super.dispatchKeyEvent(event);
        }
    }

    private void exit() {
        // If the dialog box is already displayed, do not create it again.
        if (isShowingExitDialog && Mydialog.manualExitDialog != null && Mydialog.manualExitDialog.isShowing()) {
            return;
        }

        // First, close any existing old dialog boxes
        if (Mydialog.manualExitDialog != null && Mydialog.manualExitDialog.isShowing()) {
            Mydialog.manualExitDialog.dismiss();
        }

        isShowingExitDialog = true;
        Mydialog.manualExitDialog(MainActivity.this, getString(R.string.msg_exit), new Mydialog.OnMyClickListener() {
            @Override
            public void onCancel() {
                isShowingExitDialog = false;
                if (Mydialog.manualExitDialog != null && Mydialog.manualExitDialog.isShowing()) {
                    Mydialog.manualExitDialog.dismiss();
                }
            }

            @Override
            public void onConfirm() {
                isShowingExitDialog = false;
                if (Mydialog.manualExitDialog != null && Mydialog.manualExitDialog.isShowing()) {
                    Mydialog.manualExitDialog.dismiss();
                }
                finish();
            }
        });
    }

    /**
     * Update navigation menu selection and toolbar title based on current page position
     *
     * @param position the current ViewPager2 page position
     */
    public void updateNavigationMenuSelection(int position) {
        if (navigationView == null || mainFragmentAdapter == null) {
            TRACE.w("Navigation view or adapter is null, cannot update selection");
            return;
        }

        try {
            // Get corresponding menu item ID from position
            int menuItemId = mainFragmentAdapter.getIdByPosition(position);

            // Update navigation menu checked state
            navigationView.setCheckedItem(menuItemId);
            TRACE.d("Navigation menu updated to item: " + menuItemId);

            // Update toolbar title based on position
            String title = getTitleByPosition(position);
            if (title != null) {
                setToolbarTitle(title);
                TRACE.d("Toolbar title updated to: " + title);
            } else {
                TRACE.w("Could not get title for position: " + position);
            }
        } catch (Exception e) {
            TRACE.e("Error updating navigation menu selection: " + e.getMessage());
        }
    }

    /**
     * Get title by fragment position
     *
     * @param position the fragment position
     * @return the title string, or null if not found
     */
    private String getTitleByPosition(int position) {
        String title;
        switch (position) {
            case MainFragmentAdapter.FRAGMENT_HOME:
                title = getString(R.string.menu_payment); // "Sale"
                //TRACE.d("getTitleByPosition: position=" + position + " -> title='" + title + "'");
                return title;
            case MainFragmentAdapter.FRAGMENT_TRANSACTION:
                title = getString(R.string.transaction); // "Transaction"
                // TRACE.d("getTitleByPosition: position=" + position + " -> title='" + title + "'");
                return title;
            case MainFragmentAdapter.FRAGMENT_SETTINGS:
                title = getString(R.string.menu_setting); // "Setting"
                // TRACE.d("getTitleByPosition: position=" + position + " -> title='" + title + "'");
                return title;
            default:
                TRACE.w("Unknown position: " + position);
                return null;
        }
    }
}



