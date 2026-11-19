import {
  LayoutDashboard, Users, Landmark, PiggyBank, FileText, Settings, Shield, LogOut, HelpCircle, Package, Upload, CheckCircle2, BarChart3, Database, Sliders, Ban, LogOut as LogOutIcon, Notebook, AlertCircle,
} from "lucide-react";
import { NavLink } from "@/components/NavLink";
import { useAuth } from "@/contexts/AuthContext";
import { Button } from "@/components/ui/button";
import { Avatar, AvatarFallback } from "@/components/ui/avatar";
import { Badge } from "@/components/ui/badge";
import {
  Sidebar, SidebarContent, SidebarGroup, SidebarGroupContent, SidebarGroupLabel,
  SidebarMenu, SidebarMenuButton, SidebarMenuItem, SidebarHeader, SidebarFooter, useSidebar,
} from "@/components/ui/sidebar";
import logo from '@/assets/images/logo.png';

const allMainItems = [
  { title: "Dashboard", url: "/", icon: LayoutDashboard, roles: ["admin", "treasurer", "loan_officer", "credit_committee", "auditor", "teller", "customer_support"] },
  { title: "Members", url: "/members", icon: Users, roles: ["admin", "treasurer", "loan_officer", "teller", "customer_support", "credit_committee"] },
  { title: "Loans", url: "/loans", icon: Landmark, roles: ["admin", "loan_officer", "credit_committee", "treasurer"] },
  { title: "Loan Repayments", url: "/loan-repayment-recording", icon: CheckCircle2, roles: ["teller", "treasurer"] },
  { title: "Loan Overpayments", url: "/loan-overpayments", icon: CheckCircle2, roles: ["treasurer", "admin", "teller", "auditor", "credit_committee"] },
  { title: "Savings", url: "/savings", icon: PiggyBank, roles: ["admin", "treasurer", "teller"] },
  { title: "Member Transactions", url: "/member-transaction-history", icon: FileText, roles: ["admin", "treasurer", "loan_officer", "credit_committee", "auditor"] },
  { title: "Teller Member Context", url: "/teller-member-context", icon: Users, roles: ["teller"] },
  { title: "Customer Support", url: "/customer-support-portal", icon: FileText, roles: ["customer_support"] },
  { title: "Bulk Processing", url: "/bulk-processing", icon: Upload, roles: ["treasurer", "credit_committee"] },
  { title: "Loan Migration", url: "/loan-migration", icon: Database, roles: ["treasurer", "admin"] },
  { title: "Reports", url: "/reports", icon: FileText, roles: ["admin", "treasurer", "auditor"] },
  { title: "Over-Committed Guarantors", url: "/over-committed-guarantors", icon: AlertCircle, roles: ["admin", "treasurer", "auditor", "loan_officer"] },
];

const glAccountingItems = [
  { title: "GL Configuration", url: "/gl-configuration", icon: Sliders, roles: ["admin", "treasurer"] },
  { title: "GL Journal (Debit / Credit)", url: "/gl-journal", icon: Notebook, roles: ["treasurer", "admin", "auditor", "credit_committee"] },
];

const kycItems = [
  { title: "Upload KYC Documents", url: "/kyc-upload", icon: Upload, roles: ["customer_support"] },
  { title: "Track KYC Uploads", url: "/kyc-upload-tracking", icon: FileText, roles: ["customer_support"] },
  { title: "Verify KYC Documents", url: "/kyc-approval", icon: CheckCircle2, roles: ["teller"] },
  { title: "View Member Documents", url: "/view-documents", icon: FileText, roles: ["teller"] },
];

const allAdminItems = [
  { title: "User Management", url: "/admin/users", icon: Shield, roles: ["admin", "treasurer"] },
  { title: "Member Credentials", url: "/admin/member-credentials", icon: Users, roles: ["admin", "treasurer", "customer_support"] },
  { title: "Loan Products", url: "/admin/loan-products", icon: Package, roles: ["admin"] },
  { title: "Fund Configuration", url: "/admin/fund-configuration", icon: Settings, roles: ["admin"] },
  { title: "Loan Eligibility Rules", url: "/admin/loan-eligibility-rules", icon: Settings, roles: ["admin"] },
  { title: "Audit Trail", url: "/admin/audit-trail", icon: BarChart3, roles: ["admin", "auditor"] },
  { title: "Audit Reports", url: "/audit-reports", icon: BarChart3, roles: ["admin", "auditor"] },
  // { title: "Data Migration", url: "/admin/data-migration", icon: Database, roles: ["admin", "treasurer"] }, // TODO: Not implemented
  { title: "Member Suspension", url: "/admin/member-suspension", icon: Ban, roles: ["admin", "credit_committee", "treasurer"] },
  { title: "Member Exit", url: "/admin/member-exit", icon: LogOutIcon, roles: ["admin", "credit_committee", "treasurer"] },
  { title: "Settings", url: "/settings", icon: Settings, roles: ["admin", "treasurer", "loan_officer", "credit_committee", "auditor", "teller", "customer_support"] },
  // { title: "User Guide", url: "/guide", icon: HelpCircle, roles: ["admin", "treasurer", "loan_officer", "credit_committee", "auditor", "teller", "customer_support"] }, // TODO: Not implemented
];

// Helper function to check if user has any of the required roles
const userHasRole = (userRole: string | null, requiredRoles: string[]): boolean => {
  if (!userRole) return false;
  return requiredRoles.includes(userRole.toLowerCase());
};

const roleLabels: Record<string, string> = {
  admin: "Admin", treasurer: "Treasurer", loan_officer: "Loan Officer",
  credit_committee: "Committee", auditor: "Auditor", teller: "Teller", customer_support: "Support", hr_staff: "HR Staff",
};

export function AppSidebar() {
  const { state } = useSidebar();
  const collapsed = state === "collapsed";
  const { profile, role, staffSignOut } = useAuth();

  const mainItems = allMainItems.filter(item => userHasRole(role, item.roles));
  const glItems = glAccountingItems.filter(item => userHasRole(role, item.roles));
  const kycItemsFiltered = kycItems.filter(item => userHasRole(role, item.roles));
  const adminItems = allAdminItems.filter(item => userHasRole(role, item.roles));

  return (
    <Sidebar collapsible="icon">
      <SidebarHeader className={`border-b border-sidebar-border transition-all duration-300 ${collapsed ? 'h-14 px-2 py-0' : 'h-14 px-4 py-0'}`}>
        <div className="flex items-center justify-center gap-2 h-full w-full">
          <img 
            src={collapsed ? "/Minet-Logo1.png" : logo} 
            alt="Minet SACCO" 
            style={{ height: collapsed ? 'calc(100% - 8px)' : '32px' }}
            className={collapsed ? "w-auto object-contain transition-all duration-300" : "w-auto object-contain transition-all duration-300"}
          />
          {!collapsed && (
            <span className="text-lg font-bold tracking-tight text-foreground transition-opacity duration-300">
              Minet <span className="text-primary">SACCO</span>
            </span>
          )}
        </div>
      </SidebarHeader>

      <SidebarContent>
        <SidebarGroup>
          <SidebarGroupLabel>Main Menu</SidebarGroupLabel>
          <SidebarGroupContent>
            <SidebarMenu>
              {mainItems.map((item) => (
                <SidebarMenuItem key={item.title}>
                  <SidebarMenuButton asChild tooltip={collapsed ? item.title : undefined}>
                    <NavLink to={item.url} end={item.url === "/"} className="hover:bg-accent" activeClassName="bg-accent text-accent-foreground font-medium">
                      <item.icon className={collapsed ? "h-4 w-4" : "mr-2 h-4 w-4"} />
                      {!collapsed && <span>{item.title}</span>}
                    </NavLink>
                  </SidebarMenuButton>
                </SidebarMenuItem>
              ))}
            </SidebarMenu>
          </SidebarGroupContent>
        </SidebarGroup>

        {glItems.length > 0 && (
          <SidebarGroup>
            <SidebarGroupLabel>GL/Accounting</SidebarGroupLabel>
            <SidebarGroupContent>
              <SidebarMenu>
                {glItems.map((item) => (
                  <SidebarMenuItem key={item.title}>
                    <SidebarMenuButton asChild tooltip={collapsed ? item.title : undefined}>
                      <NavLink to={item.url} className="hover:bg-accent" activeClassName="bg-accent text-accent-foreground font-medium">
                        <item.icon className={collapsed ? "h-4 w-4" : "mr-2 h-4 w-4"} />
                        {!collapsed && <span>{item.title}</span>}
                      </NavLink>
                    </SidebarMenuButton>
                  </SidebarMenuItem>
                ))}
              </SidebarMenu>
            </SidebarGroupContent>
          </SidebarGroup>
        )}

        {adminItems.length > 0 && (
          <SidebarGroup>
            <SidebarGroupLabel>Administration</SidebarGroupLabel>
            <SidebarGroupContent>
              <SidebarMenu>
                {adminItems.map((item) => (
                  <SidebarMenuItem key={item.title}>
                    <SidebarMenuButton asChild tooltip={collapsed ? item.title : undefined}>
                      <NavLink to={item.url} className="hover:bg-accent" activeClassName="bg-accent text-accent-foreground font-medium">
                        <item.icon className={collapsed ? "h-4 w-4" : "mr-2 h-4 w-4"} />
                        {!collapsed && <span>{item.title}</span>}
                      </NavLink>
                    </SidebarMenuButton>
                  </SidebarMenuItem>
                ))}
              </SidebarMenu>
            </SidebarGroupContent>
          </SidebarGroup>
        )}

        {kycItemsFiltered.length > 0 && (
          <SidebarGroup>
            <SidebarGroupLabel>KYC Management</SidebarGroupLabel>
            <SidebarGroupContent>
              <SidebarMenu>
                {kycItemsFiltered.map((item) => (
                  <SidebarMenuItem key={item.title}>
                    <SidebarMenuButton asChild tooltip={collapsed ? item.title : undefined}>
                      <NavLink to={item.url} className="hover:bg-accent" activeClassName="bg-accent text-accent-foreground font-medium">
                        <item.icon className={collapsed ? "h-4 w-4" : "mr-2 h-4 w-4"} />
                        {!collapsed && <span>{item.title}</span>}
                      </NavLink>
                    </SidebarMenuButton>
                  </SidebarMenuItem>
                ))}
              </SidebarMenu>
            </SidebarGroupContent>
          </SidebarGroup>
        )}
      </SidebarContent>

      <SidebarFooter className="border-t border-sidebar-border p-3">
        {!collapsed ? (
          <div className="space-y-3">
            <div className="flex items-center gap-3">
              <Avatar className="h-8 w-8">
                <AvatarFallback className="bg-primary/10 text-primary text-xs">
                  {profile?.full_name?.split(" ").map(n => n[0]).join("").slice(0, 2) || "U"}
                </AvatarFallback>
              </Avatar>
              <div className="flex-1 min-w-0">
                <p className="text-sm font-medium truncate">{profile?.full_name || "User"}</p>
                {role && <Badge variant="outline" className="text-[10px] px-1.5 py-0">{roleLabels[role] || role}</Badge>}
              </div>
            </div>
            <Button variant="ghost" size="sm" className="w-full justify-start text-muted-foreground hover:text-foreground" onClick={staffSignOut}>
              <LogOut className="mr-2 h-4 w-4" />Sign Out
            </Button>
          </div>
        ) : (
          <Button variant="ghost" size="icon" onClick={staffSignOut} className="mx-auto">
            <LogOut className="h-4 w-4" />
          </Button>
        )}
      </SidebarFooter>
    </Sidebar>
  );
}
