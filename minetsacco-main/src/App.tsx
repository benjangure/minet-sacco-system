import { Toaster } from "@/components/ui/toaster";
import { Toaster as Sonner } from "@/components/ui/sonner";
import { TooltipProvider } from "@/components/ui/tooltip";
import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { BrowserRouter, Routes, Route, Navigate } from "react-router-dom";
import { AuthProvider, useAuth } from "@/contexts/AuthContext";
import { RefreshProvider } from "@/contexts/RefreshContext";
import { AppLayout } from "@/components/AppLayout";
import ProtectedRoute from "@/components/ProtectedRoute";
import { Capacitor } from "@capacitor/core";
import { InstallPrompt } from "@/components/InstallPrompt";
import { MobileInstallGate } from "@/components/MobileInstallGate";
import Index from "./pages/Index";
import Login from "./pages/Login";
import ForgotPassword from "./pages/ForgotPassword";
import ResetPassword from "./pages/ResetPassword";
import MemberForgotPassword from "./pages/MemberForgotPassword";
import MemberResetPassword from "./pages/MemberResetPassword";
import Members from "./pages/Members";
import Loans from "./pages/Loans";
import Savings from "./pages/Savings";
import Reports from "./pages/Reports";
import UserManagement from "./pages/UserManagement";
import Settings from "./pages/Settings";
// import Guide from "./pages/Guide"; // TODO: User guide not yet implemented
import LoanProducts from "./pages/LoanProducts";
import FundConfiguration from "./pages/FundConfiguration";
import LoanEligibilityRules from "./pages/LoanEligibilityRules";
import BulkProcessing from "./pages/BulkProcessing";
import LoanMigration from "./pages/LoanMigration";
import LoanOverpayments from "./pages/LoanOverpayments";
import KycApproval from "./pages/KycApproval";
import KycDocumentUpload from "./pages/KycDocumentUpload";
import KycUploadTracking from "./pages/KycUploadTracking";
import ViewMemberDocuments from "./pages/ViewMemberDocuments";
import NotFound from "./pages/NotFound";
import MemberLogin from "./pages/MemberLogin";
import PasswordSetup from "./pages/PasswordSetup";
import MemberCredentials from "./pages/MemberCredentials";
import MemberDashboard from "./pages/MemberDashboard";
import MemberAccountStatement from "./pages/MemberAccountStatement";
import MemberLoanBalances from "./pages/MemberLoanBalances";
import MemberLoanApplication from "./pages/MemberLoanApplication";
import MyGuarantees from "./pages/MyGuarantees";
import { AuditTrail } from "./pages/AuditTrail";
import LoanRepaymentRequests from "./pages/LoanRepaymentRequests";
import LoanRepaymentRecording from "./pages/LoanRepaymentRecording";
import MemberLoanRepaymentStatus from "./pages/MemberLoanRepaymentStatus";
import MemberSettings from "./pages/MemberSettings";
import MemberTransactionHistory from "./pages/MemberTransactionHistory";
import TellerMemberContext from "./pages/TellerMemberContext";
import CustomerSupportPortal from "./pages/CustomerSupportPortal";
import AuditReports from "./pages/AuditReports";
import GLConfiguration from "./pages/GLConfiguration";
import GLJournal from "./pages/GLJournal";
// import DataMigration from "./pages/DataMigration"; // TODO: Old data migration page - replaced by Loan Migration
// import DataMigrationMakerChecker from "./pages/DataMigrationMakerChecker"; // TODO: Not in use
import MemberSuspension from "./pages/MemberSuspension";
import MemberExit from "./pages/MemberExit";
import OverCommittedGuarantors from "./pages/OverCommittedGuarantors";


const queryClient = new QueryClient();

function PublicRoute({ children }: { children: React.ReactNode }) {
  const { session, loading } = useAuth();
  if (loading) return <div className="flex min-h-app items-center justify-center"><div className="animate-spin h-8 w-8 border-4 border-primary border-t-transparent rounded-full" /></div>;
  if (session) return <Navigate to="/dashboard" replace />;
  return <>{children}</>;
}

function RootRoute() {
  const { session, loading, user } = useAuth();
  if (loading) return <div className="flex min-h-app items-center justify-center"><div className="animate-spin h-8 w-8 border-4 border-primary border-t-transparent rounded-full" /></div>;
  
  // If logged in, redirect based on role
  if (session) {
    if (user?.role === 'MEMBER') {
      return <Navigate to="/member/dashboard" replace />;
    }
    return <Navigate to="/dashboard" replace />;
  }
  
  // Check if running as mobile app (APK)
  const isMobileApp = Capacitor.isNativePlatform();
  
  // Default to member portal for mobile app, staff login for web
  return <Navigate to={isMobileApp ? "/member/login" : "/login"} replace />;
}

const AppRoutes = () => (
  <Routes>
    {/* Admin/Staff Routes */}
    <Route path="/login" element={<PublicRoute><Login /></PublicRoute>} />
    <Route path="/admin" element={<PublicRoute><Login /></PublicRoute>} />
    <Route path="/forgot-password" element={<PublicRoute><ForgotPassword /></PublicRoute>} />
    <Route path="/reset-password" element={<ResetPassword />} />
    
    {/* Member Login & Password Reset */}
    <Route path="/member/login" element={<MemberLogin />} />
    <Route path="/member/password-setup" element={<PasswordSetup />} />
    <Route path="/member/forgot-password" element={<MemberForgotPassword />} />
    <Route path="/member/reset-password" element={<MemberResetPassword />} />
    
    <Route path="/" element={<RootRoute />} />
    <Route path="/dashboard" element={<ProtectedRoute><AppLayout><Index /></AppLayout></ProtectedRoute>} />
    <Route path="/members" element={<ProtectedRoute><AppLayout><Members /></AppLayout></ProtectedRoute>} />
    <Route path="/loans" element={<ProtectedRoute><AppLayout><Loans /></AppLayout></ProtectedRoute>} />
    <Route path="/loan-repayment-requests" element={<ProtectedRoute><AppLayout><LoanRepaymentRequests /></AppLayout></ProtectedRoute>} />
    <Route path="/loan-repayment-recording" element={<ProtectedRoute><AppLayout><LoanRepaymentRecording /></AppLayout></ProtectedRoute>} />
    <Route path="/loan-overpayments" element={<ProtectedRoute><AppLayout><LoanOverpayments /></AppLayout></ProtectedRoute>} />
    <Route path="/savings" element={<ProtectedRoute><AppLayout><Savings /></AppLayout></ProtectedRoute>} />
    <Route path="/member-transaction-history" element={<ProtectedRoute><AppLayout><MemberTransactionHistory /></AppLayout></ProtectedRoute>} />
    <Route path="/teller-member-context" element={<ProtectedRoute><AppLayout><TellerMemberContext /></AppLayout></ProtectedRoute>} />
    <Route path="/customer-support-portal" element={<ProtectedRoute><AppLayout><CustomerSupportPortal /></AppLayout></ProtectedRoute>} />
    <Route path="/audit-reports" element={<ProtectedRoute><AppLayout><AuditReports /></AppLayout></ProtectedRoute>} />
    <Route path="/reports" element={<ProtectedRoute><AppLayout><Reports /></AppLayout></ProtectedRoute>} />
    <Route path="/over-committed-guarantors" element={<ProtectedRoute><AppLayout><OverCommittedGuarantors /></AppLayout></ProtectedRoute>} />
    <Route path="/gl-manual-entries" element={<Navigate to="/gl-journal" replace />} />
    <Route path="/gl-journal" element={<ProtectedRoute><AppLayout><GLJournal /></AppLayout></ProtectedRoute>} />
    <Route path="/gl-configuration" element={<ProtectedRoute><AppLayout><GLConfiguration /></AppLayout></ProtectedRoute>} />
    <Route path="/bulk-processing" element={<ProtectedRoute><AppLayout><BulkProcessing /></AppLayout></ProtectedRoute>} />
    <Route path="/loan-migration" element={<ProtectedRoute><AppLayout><LoanMigration /></AppLayout></ProtectedRoute>} />
    
    {/* Admin Routes */}
    <Route path="/admin/users" element={<ProtectedRoute><AppLayout><UserManagement /></AppLayout></ProtectedRoute>} />
    <Route path="/admin/member-credentials" element={<ProtectedRoute><AppLayout><MemberCredentials /></AppLayout></ProtectedRoute>} />
    <Route path="/admin/loan-products" element={<ProtectedRoute><AppLayout><LoanProducts /></AppLayout></ProtectedRoute>} />
    <Route path="/admin/fund-configuration" element={<ProtectedRoute><AppLayout><FundConfiguration /></AppLayout></ProtectedRoute>} />
    <Route path="/admin/loan-eligibility-rules" element={<ProtectedRoute><AppLayout><LoanEligibilityRules /></AppLayout></ProtectedRoute>} />
    <Route path="/admin/audit-trail" element={<ProtectedRoute><AppLayout><AuditTrail /></AppLayout></ProtectedRoute>} />
    {/* <Route path="/admin/data-migration" element={<ProtectedRoute><AppLayout><DataMigration /></AppLayout></ProtectedRoute>} /> */}
    {/* TODO: Old data migration replaced by /loan-migration */}
    <Route path="/admin/member-suspension" element={<ProtectedRoute><AppLayout><MemberSuspension /></AppLayout></ProtectedRoute>} />
    <Route path="/admin/member-exit" element={<ProtectedRoute><AppLayout><MemberExit /></AppLayout></ProtectedRoute>} />
    <Route path="/settings" element={<ProtectedRoute><AppLayout><Settings /></AppLayout></ProtectedRoute>} />
    {/* <Route path="/guide" element={<ProtectedRoute><AppLayout><Guide /></AppLayout></ProtectedRoute>} /> */}
    {/* TODO: User guide not yet implemented */}
    
    {/* KYC Routes */}
    <Route path="/kyc-approval" element={<ProtectedRoute><AppLayout><KycApproval /></AppLayout></ProtectedRoute>} />
    <Route path="/kyc-document-upload" element={<ProtectedRoute><AppLayout><KycDocumentUpload /></AppLayout></ProtectedRoute>} />
    <Route path="/kyc-upload" element={<ProtectedRoute><AppLayout><KycDocumentUpload /></AppLayout></ProtectedRoute>} />
    <Route path="/kyc-upload-tracking" element={<ProtectedRoute><AppLayout><KycUploadTracking /></AppLayout></ProtectedRoute>} />
    <Route path="/view-documents" element={<ProtectedRoute><AppLayout><ViewMemberDocuments /></AppLayout></ProtectedRoute>} />
    {/* <Route path="/data-migration-maker-checker" element={<ProtectedRoute><AppLayout><DataMigrationMakerChecker /></AppLayout></ProtectedRoute>} /> */}
    {/* TODO: Not in use */}
    
    <Route 
      path="/member/my-guarantees" 
      element={
        <ProtectedRoute requiredRole="MEMBER">
          <MyGuarantees />
        </ProtectedRoute>
      } 
    />
    <Route 
      path="/member/loan-repayment-status/:requestId" 
      element={
        <ProtectedRoute requiredRole="MEMBER">
          <MemberLoanRepaymentStatus />
        </ProtectedRoute>
      } 
    />
    <Route 
      path="/member/settings" 
      element={
        <ProtectedRoute requiredRole="MEMBER">
          <MemberSettings />
        </ProtectedRoute>
      } 
    />
    
    {/* Member Portal Routes */}
    <Route 
      path="/member" 
      element={
        <Navigate to="/member/login" replace />
      } 
    />
    <Route 
      path="/member/dashboard" 
      element={
        <ProtectedRoute requiredRole="MEMBER">
          <MemberDashboard />
        </ProtectedRoute>
      } 
    />
    <Route 
      path="/member/account-statement" 
      element={
        <ProtectedRoute requiredRole="MEMBER">
          <MemberAccountStatement />
        </ProtectedRoute>
      } 
    />
    <Route 
      path="/member/loan-balances" 
      element={
        <ProtectedRoute requiredRole="MEMBER">
          <MemberLoanBalances />
        </ProtectedRoute>
      } 
    />
    <Route 
      path="/member/apply-loan" 
      element={
        <ProtectedRoute requiredRole="MEMBER">
          <MemberLoanApplication />
        </ProtectedRoute>
      } 
    />
    <Route 
      path="/member/transaction-history" 
      element={
        <ProtectedRoute requiredRole="MEMBER">
          <MemberTransactionHistory />
        </ProtectedRoute>
      } 
    />
    
    {/* 404 */}
    <Route path="*" element={<NotFound />} />
  </Routes>
);

const App = () => (
  <QueryClientProvider client={queryClient}>
    <TooltipProvider>
      <Toaster />
      <Sonner />
      <BrowserRouter future={{
        v7_startTransition: true,
        v7_relativeSplatPath: true
      }}>
        <InstallPrompt />
        <AuthProvider>
          <RefreshProvider>
            <MobileInstallGate>
              <AppRoutes />
            </MobileInstallGate>
          </RefreshProvider>
        </AuthProvider>
      </BrowserRouter>
    </TooltipProvider>
  </QueryClientProvider>
);

export default App;
