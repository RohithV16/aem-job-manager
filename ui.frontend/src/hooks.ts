import { keepPreviousData, useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import {
  fetchAudit,
  fetchJob,
  fetchJobs,
  fetchMeta,
  fetchStats,
  fetchVendorHealth,
  fetchVendors,
  postAction,
  purgeAudit,
  type AuditParams,
  type JobQueryParams,
} from './api/client';

export function useMeta() {
  return useQuery({
    queryKey: ['meta'],
    queryFn: fetchMeta,
    staleTime: 5 * 60_000,
    retry: 0,
  });
}

export function useJobs(params: JobQueryParams, autoRefresh = 20) {
  return useQuery({
    queryKey: ['jobs', params],
    queryFn: ({ signal }) => fetchJobs(params, signal),
    placeholderData: keepPreviousData,
    refetchInterval: (query) => {
      if (document.hidden || autoRefresh <= 0) return false;
      const data = query.state.data;
      const busy = (data?.summary.active ?? 0) + (data?.summary.queued ?? 0);
      return busy > 0 ? Math.min(autoRefresh, 5) * 1_000 : autoRefresh * 1_000;
    },
    refetchIntervalInBackground: false,
  });
}

export function useStats(params: Pick<JobQueryParams, 'scope' | 'topics' | 'vendor'>) {
  return useQuery({
    queryKey: ['stats', params],
    queryFn: () => fetchStats(params),
    placeholderData: keepPreviousData,
    refetchInterval: () => (document.hidden ? false : 15_000),
    refetchIntervalInBackground: false,
  });
}

export function useJob(id: string | null) {
  return useQuery({
    queryKey: ['job', id],
    queryFn: () => fetchJob(id as string),
    enabled: Boolean(id),
    placeholderData: keepPreviousData,
    refetchInterval: (query) => {
      const job = query.state.data;
      if (!job || job.terminal) return false;
      return document.hidden ? false : 4_000;
    },
    refetchIntervalInBackground: false,
  });
}

export function useAudit(params: AuditParams, enabled: boolean) {
  return useQuery({
    queryKey: ['audit', params],
    queryFn: () => fetchAudit(params),
    enabled,
    placeholderData: keepPreviousData,
  });
}

export function useVendors() {
  return useQuery({
    queryKey: ['vendors'],
    queryFn: fetchVendors,
    staleTime: 60_000,
  });
}

export function useVendorHealth(id: string, enabled: boolean) {
  return useQuery({
    queryKey: ['vendor-health', id],
    queryFn: () => fetchVendorHealth(id),
    enabled,
    staleTime: 60_000,
    retry: 0,
  });
}

export function useJobAction() {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: ({ action, jobIds, reason }: { action: string; jobIds: string[]; reason: string }) =>
      postAction(action, jobIds, reason),
    onSuccess: (_data, variables) => {
      queryClient.invalidateQueries({ queryKey: ['jobs'] });
      queryClient.invalidateQueries({ queryKey: ['stats'] });
      queryClient.invalidateQueries({ queryKey: ['audit'] });
      variables.jobIds.forEach((id) => queryClient.invalidateQueries({ queryKey: ['job', id] }));
    },
  });
}

export function usePurgeAudit() {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: (days: number) => purgeAudit(days),
    onSuccess: () => {
      queryClient.invalidateQueries({ queryKey: ['audit'] });
    },
  });
}
